package com.atomcode.androidplayer.render

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * V0.5 滤镜渲染视图（镜像 + 亮度，GL 渲染管线）：
 *
 * 渲染链路：解码器 → SurfaceTexture(OES 外部纹理) → 本视图着色器（镜像/亮度 uniform）→ 屏幕。
 * 依赖内核抽象层的"渲染分离"设计（docs/learning/06）：SurfaceTexture 包装成 Surface 后经
 * KernelPlayer.attachSurface 交给内核，双内核（Media3 setVideoSurface / ijk setSurface）通吃。
 *
 * - 帧驱动：RENDERMODE_WHEN_DIRTY，onFrameAvailable 才 requestRender（省电，不走持续渲染）
 * - 画面比例：视频宽高比 vs 视图宽高比计算 uScale（FIT 语义），旋转 90/270 交换宽高
 * - 镜像：片元着色器翻转纹理 U 坐标；亮度：片元 RGB 乘系数（0~1，1 为原始）
 * - attachKernel 的接线回调保证在主线程执行（内核的 Player 调用有线程约束）
 */
class EffectRenderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {

    private companion object {
        private val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTextureCoord;
            uniform mat4 uSTMatrix;
            uniform vec2 uScale;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition.xy * uScale, 0.0, 1.0);
                vTexCoord = (uSTMatrix * aTextureCoord).xy;
            }
        """.trimIndent()

        private val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D sTexture;
            uniform float uBrightness;
            uniform float uMirror;
            void main() {
                vec2 tc = vTexCoord;
                tc.x = mix(tc.x, 1.0 - tc.x, uMirror);
                vec4 color = texture2D(sTexture, tc);
                gl_FragColor = vec4(color.rgb * uBrightness, color.a);
            }
        """.trimIndent()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 内核接线动作：GL Surface 就绪后（主线程）把 Surface 交给内核 */
    @Volatile
    private var attachAction: ((Surface) -> Unit)? = null

    @Volatile
    private var brightness = 1.0f

    @Volatile
    private var mirror = false

    @Volatile
    private var videoWidth = 0

    @Volatile
    private var videoHeight = 0

    @Volatile
    private var rotationDegrees = 0

    private val effectRenderer = EffectRenderer()

    init {
        setEGLContextClientVersion(2)
        // 保 EGL 上下文：onPause/onResume 不销毁纹理与 SurfaceTexture（Surface 不失效）
        preserveEGLContextOnPause = true
        setRenderer(effectRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /**
     * 内核接线：GL Surface 就绪（或早已就绪）时回调 attach，主线程执行。
     * 重复调用以最后一次为准；EGL 上下文重建后会再次回调（Surface 换新）。
     */
    fun attachKernel(attach: (Surface) -> Unit) {
        attachAction = attach
        effectRenderer.existingSurface()?.let { s ->
            mainHandler.post { attachAction?.invoke(s) }
        }
    }

    /** 停止向内核供给 Surface（保留 GL 资源与 SurfaceTexture，便于再次开启） */
    fun deactivate() {
        attachAction = null
    }

    /** 亮度系数 0~1（1 = 原始画面） */
    fun setBrightness(value: Float) {
        brightness = value.coerceIn(0f, 1f)
    }

    fun currentBrightness(): Float = brightness

    fun setMirror(enabled: Boolean) {
        mirror = enabled
    }

    fun isMirror(): Boolean = mirror

    /** 由宿主转发内核 onVideoSizeChanged（旋转 90/270 时宽高比计算交换宽高） */
    fun setVideoSize(w: Int, h: Int, rotation: Int) {
        videoWidth = w
        videoHeight = h
        rotationDegrees = rotation
    }

    private inner class EffectRenderer : Renderer {

        private var program = 0
        private var textureId = 0
        private var st: SurfaceTexture? = null

        @Volatile
        private var surface: Surface? = null

        private var aPositionLoc = 0
        private var aTexCoordLoc = 0
        private var uSTMatrixLoc = 0
        private var uScaleLoc = 0
        private var uBrightnessLoc = 0
        private var uMirrorLoc = 0
        private var sTextureLoc = 0

        private val stMatrix = FloatArray(16)
        private var viewW = 0
        private var viewH = 0

        private val quadPos: FloatBuffer = floatArrayOf(
            -1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f,
        ).toGlBuffer()

        private val quadTex: FloatBuffer = floatArrayOf(
            0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f,
        ).toGlBuffer()

        fun existingSurface(): Surface? = surface

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            program = buildProgram()
            aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTextureCoord")
            uSTMatrixLoc = GLES20.glGetUniformLocation(program, "uSTMatrix")
            uScaleLoc = GLES20.glGetUniformLocation(program, "uScale")
            uBrightnessLoc = GLES20.glGetUniformLocation(program, "uBrightness")
            uMirrorLoc = GLES20.glGetUniformLocation(program, "uMirror")
            sTextureLoc = GLES20.glGetUniformLocation(program, "sTexture")

            // EGL 上下文重建场景：旧纹理 id 已失效，先释放旧 ST 再新建
            st?.release()
            surface?.release()

            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            textureId = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val newSt = SurfaceTexture(textureId)
            // 无 handler：回调落在创建 ST 的 GL 线程，requestRender 线程安全
            newSt.setOnFrameAvailableListener { requestRender() }
            st = newSt
            surface = Surface(newSt)

            val action = attachAction
            val s = surface
            if (action != null && s != null) {
                mainHandler.post { action(s) }
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewW = width
            viewH = height
        }

        override fun onDrawFrame(gl: GL10?) {
            val texture = st ?: return
            texture.updateTexImage()
            texture.getTransformMatrix(stMatrix)

            GLES20.glViewport(0, 0, viewW, viewH)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniform1i(sTextureLoc, 0)
            GLES20.glUniformMatrix4fv(uSTMatrixLoc, 1, false, stMatrix, 0)

            val scale = computeFitScale()
            GLES20.glUniform2f(uScaleLoc, scale[0], scale[1])
            GLES20.glUniform1f(uBrightnessLoc, brightness)
            GLES20.glUniform1f(uMirrorLoc, if (mirror) 1f else 0f)

            GLES20.glEnableVertexAttribArray(aPositionLoc)
            GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, quadPos)
            GLES20.glEnableVertexAttribArray(aTexCoordLoc)
            GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, quadTex)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPositionLoc)
            GLES20.glDisableVertexAttribArray(aTexCoordLoc)
        }

        /** FIT 语义：视频填满较长的视图维度，另一个维度留黑边；旋转 90/270 交换宽高 */
        private fun computeFitScale(): FloatArray {
            if (videoWidth <= 0 || videoHeight <= 0 || viewW <= 0 || viewH <= 0) {
                return floatArrayOf(1f, 1f)
            }
            val swap = rotationDegrees == 90 || rotationDegrees == 270
            val vw = if (swap) videoHeight else videoWidth
            val vh = if (swap) videoWidth else videoHeight
            val videoAspect = vw.toFloat() / vh
            val viewAspect = viewW.toFloat() / viewH
            return if (videoAspect > viewAspect) {
                floatArrayOf(1f, viewAspect / videoAspect)
            } else {
                floatArrayOf(videoAspect / viewAspect, 1f)
            }
        }

        private fun buildProgram(): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            val status = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                throw IllegalStateException("Effect program link failed: $log")
            }
            return p
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Effect shader compile failed: $log")
            }
            return shader
        }

        private fun FloatArray.toGlBuffer(): FloatBuffer =
            ByteBuffer.allocateDirect(size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(this)
                .apply { position(0) }
    }
}
