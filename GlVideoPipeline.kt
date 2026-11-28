package com.civiprocam.xiaomi14civi.video

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.view.Surface
import com.civiprocam.xiaomi14civi.model.ColorProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent OpenGL ES 3.0 pipeline bridging Camera2 input SurfaceTexture to:
 *  1) Live Preview Surface (with optional Focus Peaking, Zebra Stripes, Rec.709 LUT preview)
 *  2) Persistent MediaCodec HEVC/H.265 Encoder Surface (clean output without HUD overlays)
 *
 * Because MediaCodec stays bound to this EGL encoder surface while Camera2 closes and re-opens
 * a different physical lens (e.g., 1x -> 0.6x -> 2x -> Front), recording continues seamlessly
 * into a single unbroken 4K 60fps MP4 file!
 */
class GlVideoPipeline {

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var oesTextureId: Int = 0
    private var programId: Int = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraInputSurface: Surface? = null

    @Volatile var colorProfile: ColorProfile = ColorProfile.LEICA_AUTHENTIC
    @Volatile var focusPeakingEnabled: Boolean = false
    @Volatile var zebraEnabled: Boolean = false
    @Volatile var cinema239Matte: Boolean = false
    @Volatile var starTrailsBlend: Boolean = false
    val isLensSwitching = AtomicBoolean(false)

    private val texMatrix = FloatArray(16)
    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                    1f, -1f, 1f, 0f,
                    -1f, 1f, 0f, 1f,
                    1f, 1f, 1f, 1f
                )
            )
            position(0)
        }

    fun initialize(previewSurface: Surface, width: Int, height: Int): Surface {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0)
        eglConfig = configs[0]

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        previewEglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, eglConfig, previewSurface, intArrayOf(EGL14.EGL_NONE), 0
        )
        EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)

        programId = compileProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        oesTextureId = textures[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        val st = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(width, height)
        }
        cameraSurfaceTexture = st
        cameraInputSurface = Surface(st)
        return cameraInputSurface!!
    }

    fun attachEncoderSurface(encoderSurface: Surface) {
        detachEncoderSurface()
        encoderEglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, eglConfig, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0
        )
    }

    fun detachEncoderSurface() {
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    fun renderFrame(
        previewW: Int,
        previewH: Int,
        encoderW: Int,
        encoderH: Int,
        presentationTimeNs: Long
    ) {
        val st = cameraSurfaceTexture ?: return
        if (!isLensSwitching.get()) {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        }

        // 1. Render to Preview Surface (with Pro monitoring overlays: peaking, zebras, LUT preview)
        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)
            GLES30.glViewport(0, 0, previewW, previewH)
            drawQuad(isEncoderPass = false)
            EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
        }

        // 2. Render clean graded/LOG frame to persistent MediaCodec Encoder Surface
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)
            GLES30.glViewport(0, 0, encoderW, encoderH)
            drawQuad(isEncoderPass = true)
            android.opengl.EGLExt.eglPresentationTimeANDROID(
                eglDisplay, encoderEglSurface, presentationTimeNs
            )
            EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
        }
    }

    private fun drawQuad(isEncoderPass: Boolean) {
        GLES30.glUseProgram(programId)
        val uTexMatrix = GLES30.glGetUniformLocation(programId, "uTexMatrix")
        val uLutMode = GLES30.glGetUniformLocation(programId, "uLutMode")
        val uPeaking = GLES30.glGetUniformLocation(programId, "uFocusPeaking")
        val uZebra = GLES30.glGetUniformLocation(programId, "uZebra")
        val uCinema = GLES30.glGetUniformLocation(programId, "uCinemaMatte")

        GLES30.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        // If LOG + Rec709 preview is active: preview shows Rec.709 (mode 0), encoder records flat LOG (mode 3)
        val effectiveLut = if (colorProfile == ColorProfile.LOG_WITH_REC709_PREVIEW) {
            if (isEncoderPass) 3 else 0
        } else {
            colorProfile.lutId
        }
        GLES30.glUniform1i(uLutMode, effectiveLut)
        GLES30.glUniform1i(uPeaking, if (!isEncoderPass && focusPeakingEnabled) 1 else 0)
        GLES30.glUniform1i(uZebra, if (!isEncoderPass && zebraEnabled) 1 else 0)
        GLES30.glUniform1i(uCinema, if (cinema239Matte) 1 else 0)

        quadVertices.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadVertices)
        quadVertices.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadVertices)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        detachEncoderSurface()
        cameraInputSurface?.release()
        cameraSurfaceTexture?.release()
        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
        }
        if (eglContext != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglDestroyContext(eglDisplay, eglContext)
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglTerminate(eglDisplay)
        }
    }

    private fun compileProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            return s
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(prog, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(prog)
        return prog
    }

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aTex;
            uniform mat4 uTexMatrix;
            out vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            in vec2 vTex;
            uniform samplerExternalOES uTex;
            uniform int uLutMode;
            uniform int uFocusPeaking;
            uniform int uZebra;
            uniform int uCinemaMatte;
            out vec4 fragColor;

            vec3 toLogProfile(vec3 c) {
                // Cinema-style logarithmic curve preserving highlight roll-off for color grading
                vec3 lin = pow(max(c, 0.0), vec3(2.2));
                return log(lin * 5.555556 + 0.052272) / log(10.0) * 0.247190 + 0.385537;
            }

            vec3 leicaAuthentic(vec3 c) {
                // Rich shadow contrast, subtle micro-vignette, restrained natural saturation
                vec3 contrasted = smoothstep(0.02, 0.98, c);
                float luma = dot(contrasted, vec3(0.2126, 0.7152, 0.0722));
                vec3 sat = mix(vec3(luma), contrasted, 0.94);
                float dist = distance(vTex, vec2(0.5));
                float vig = smoothstep(0.92, 0.32, dist);
                return sat * mix(0.84, 1.0, vig);
            }

            vec3 leicaVibrant(vec3 c) {
                float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
                vec3 boosted = mix(vec3(luma), c, 1.18);
                return pow(clamp(boosted, 0.0, 1.0), vec3(0.96));
            }

            void main() {
                if (uCinemaMatte == 1 && (vTex.y < 0.12 || vTex.y > 0.88)) {
                    fragColor = vec4(0.0, 0.0, 0.0, 1.0);
                    return;
                }
                vec3 col = texture(uTex, vTex).rgb;
                if (uLutMode == 0) {
                    col = leicaAuthentic(col);
                } else if (uLutMode == 1) {
                    col = leicaVibrant(col);
                } else if (uLutMode == 2) {
                    float g = dot(col, vec3(0.299, 0.587, 0.114));
                    col = vec3(smoothstep(0.08, 0.92, g));
                } else if (uLutMode == 3) {
                    col = toLogProfile(col);
                }

                // Pro Video Focus Peaking (Sobel edge detection highlighted in cyan)
                if (uFocusPeaking == 1) {
                    vec2 px = vec2(1.0 / 1920.0, 1.0 / 1080.0);
                    float gx = dot(texture(uTex, vTex + vec2(px.x, 0.0)).rgb - texture(uTex, vTex - vec2(px.x, 0.0)).rgb, vec3(0.33));
                    float gy = dot(texture(uTex, vTex + vec2(0.0, px.y)).rgb - texture(uTex, vTex - vec2(0.0, px.y)).rgb, vec3(0.33));
                    if (length(vec2(gx, gy)) > 0.14) {
                        col = mix(col, vec3(0.0, 0.95, 1.0), 0.75);
                    }
                }

                // Pro Video Zebra Stripes (>95% IRE overexposure warning)
                if (uZebra == 1) {
                    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
                    if (luma > 0.95) {
                        float stripe = step(0.5, fract((gl_FragCoord.x + gl_FragCoord.y) * 0.08));
                        col = mix(col, vec3(1.0, 0.15, 0.15), stripe * 0.65);
                    }
                }

                fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """
    }
}
