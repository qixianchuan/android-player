package com.atomcode.androidplayer.render

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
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
        private const val TAG = "EffectRenderView"

        private val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTextureCoord;
            uniform mat4 uSTMatrix;
            uniform vec2 uScale;
            uniform float uZoom;
            uniform vec2 uOffset;
            varying vec2 vTexCoord;
            void main() {
                // FIT 缩放 × 手势缩放（中心缩放）+ 手势平移（NDC）
                gl_Position = vec4(aPosition.xy * uScale * uZoom + uOffset, 0.0, 1.0);
                vTexCoord = (uSTMatrix * aTextureCoord).xy;
            }
        """.trimIndent()

        private val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            uniform float uBrightness;
            uniform float uMirror;
            uniform float uContrast;
            uniform float uSaturation;
            uniform float uTemperature;
            void main() {
                vec2 tc = vTexCoord;
                tc.x = mix(tc.x, 1.0 - tc.x, uMirror);
                vec4 color = texture2D(sTexture, tc);
                // 亮度（乘法）→ 对比度（围绕 0.5 拉伸）→ 饱和度（亮度混合）→ 色温（暖 r+/b-）
                vec3 rgb = color.rgb * uBrightness;
                rgb = (rgb - 0.5) * uContrast + 0.5;
                float lum = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                rgb = mix(vec3(lum), rgb, uSaturation);
                rgb.r += uTemperature * 0.2;
                rgb.b -= uTemperature * 0.2;
                gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), color.a);
            }
        """.trimIndent()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * R63 F-2：视图已 detach。
     *
     * GLSurfaceView 在 `onDetachedFromWindow` 里把内部 `mGLThread` 置 null，此后调用
     * `queueEvent(...)` 会抛 `IllegalStateException("GLSurfaceView has not been created yet")`。
     * 而主 Looper 在 Activity `onDestroy` 返回后**仍会处理已入队消息**，所以
     * "onSurfaceCreated 重入时 post 了一个释放任务 → 紧接着用户返回"这条时序必然崩。
     * 置位后释放任务改为直接在主线程释放（此时已无活着的 GL 消费者，语义一致）。
     */
    @Volatile
    private var detached = false

    /** 内核接线动作：GL Surface 就绪后（主线程）把 Surface 交给内核 */
    @Volatile
    private var attachAction: ((Surface) -> Unit)? = null

    @Volatile
    private var brightness = 1.0f

    @Volatile
    private var mirror = false

    // R12 滤镜扩展：对比度/饱和度/色温（GL 线程读，主线程写）
    @Volatile
    private var contrast = 1.0f

    @Volatile
    private var saturation = 1.0f

    @Volatile
    private var temperature = 0.0f

    // R12 双指缩放平移（NDC 空间，中心缩放）
    @Volatile
    private var zoom = 1.0f

    @Volatile
    private var offsetX = 0.0f

    @Volatile
    private var offsetY = 0.0f

    @Volatile
    private var videoWidth = 0

    @Volatile
    private var videoHeight = 0

    @Volatile
    private var rotationDegrees = 0

    // R62：GL 线程每帧回写的 FIT 缩放，供主线程 clampOffset 按轴限幅（留边视频可平移边界
    // 是 scale*zoom-1，旧实现漏算 scale 可把画面整帧拖出屏幕）
    @Volatile
    private var fitScaleX = 1f

    @Volatile
    private var fitScaleY = 1f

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
     *
     * R51：**Surface 与 attachAction 都在 post 执行时才取**。两个方向都要防：
     * - 捕获 Surface：若 post 与执行之间发生 EGL 上下文重建，捕获的就是**已被释放的旧 Surface**；
     * - 捕获 attachAction：若期间调用了 [deactivate]（用户关滤镜），捕获的旧动作会把内核
     *   重新挂回本视图，而主界面此时显示 PlayerView → 黑屏。
     */
    fun attachKernel(attach: (Surface) -> Unit) {
        attachAction = attach
        if (effectRenderer.existingSurface() != null) {
            mainHandler.post {
                effectRenderer.existingSurface()?.let { s -> attachAction?.invoke(s) }
            }
        }
    }

    /** 停止向内核供给 Surface（保留 GL 资源与 SurfaceTexture，便于再次开启） */
    fun deactivate() {
        attachAction = null
    }

    /**
     * R63 F-16：释放 GL 侧持有的 native 对象（实现见内部类 [EffectRenderer.releaseGlObjects]）。
     *
     * 原先 `onSurfaceCreated` 每次都新建 `SurfaceTexture` + `Surface`（含 EGL 上下文丢失重建）
     * 却**没有任何 release**，`onDetachedFromWindow` / `onDestroy` 也没覆写
     * → 每个 Activity 实例泄漏 2 个 native 对象。
     * `Media3ControllerKernel.detachKernel()` 只 `setSurface(null)`，不会 release GL 侧对象。
     */
    override fun onDetachedFromWindow() {
        detached = true
        super.onDetachedFromWindow()
        // st / surface 是内部类 EffectRenderer 的字段，释放逻辑放在那边
        effectRenderer.releaseGlObjects()
        // 顺带断开接线动作：detach 后若还有 mainHandler.post 排队（接管/释放那条），
        // attachAction 留着就会把内核挂回一个已销毁视图的 Surface
        attachAction = null
    }

    /** R62：WHEN_DIRTY 下重绘只由新帧驱动——暂停/末帧时解码器不再产帧，
     *  参数 setter 若不主动 requestRender，调色/缩放画面纹丝不动（滑杆看起来是坏的） */
    private fun markDirty() = requestRender()

    /** 亮度系数 0~1（1 = 原始画面） */
    fun setBrightness(value: Float) {
        brightness = value.coerceIn(0f, 1f)
        markDirty()
    }

    fun currentBrightness(): Float = brightness

    fun setMirror(enabled: Boolean) {
        mirror = enabled
        markDirty()
    }

    fun isMirror(): Boolean = mirror

    /** 对比度 0.5~1.5（1 = 原始），围绕中间调拉伸 */
    fun setContrast(value: Float) {
        contrast = value.coerceIn(0.5f, 1.5f)
        markDirty()
    }

    fun currentContrast(): Float = contrast

    /** 饱和度 0~2（0 黑白 / 1 原始 / 2 浓郁） */
    fun setSaturation(value: Float) {
        saturation = value.coerceIn(0f, 2f)
        markDirty()
    }

    fun currentSaturation(): Float = saturation

    /** 色温 -0.5~0.5（负冷正暖，0 = 原始） */
    fun setTemperature(value: Float) {
        temperature = value.coerceIn(-0.5f, 0.5f)
        markDirty()
    }

    fun currentTemperature(): Float = temperature

    /** 双指缩放：累积相对因子，1~5 倍；回落 1 倍时清平移 */
    fun applyZoom(factor: Float) {
        zoom = (zoom * factor).coerceIn(1f, 5f)
        applyZoomInternal()
    }

    /** 双指平移：入参为视图归一化位移（x 右正、y 上正），仅放大后可拖动 */
    fun applyPan(dxNorm: Float, dyNorm: Float) {
        if (zoom <= 1f) return
        offsetX += dxNorm * 2f
        offsetY += dyNorm * 2f
        clampOffset()
        markDirty()
    }

    /** 复位缩放平移（滤镜面板按钮用） */
    fun resetTransform() {
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        markDirty()
    }

    private fun applyZoomInternal() {
        if (zoom <= 1.001f) {
            offsetX = 0f
            offsetY = 0f
        } else {
            clampOffset()
        }
        markDirty()
    }

    private fun clampOffset() {
        // R62 纠正：按 FIT 语义无法用真实宽高比（没考虑 fitScale，fitScale<1 时）——
        // "治好了"约等于 |offset| ≤ fitScale*zoom - 1，看似漏算 fitScale 其实 21:9 的视频
        // 在 16:9 视口里 letterbox 垂直方向没空间，fitScale 才 1，真会被拖出全屏
        val limX = (fitScaleX * zoom - 1f).coerceAtLeast(0f)
        val limY = (fitScaleY * zoom - 1f).coerceAtLeast(0f)
        offsetX = offsetX.coerceIn(-limX, limX)
        offsetY = offsetY.coerceIn(-limY, limY)
    }

    /**
     * R63 F-5：重算 fitScale 并**立即重新限幅**（实现见内部类
     * [EffectRenderer.refreshFitScaleAndClamp]——`computeFitScale` 是内部类成员）。
     *
     * 原状：[fitScaleX] / [fitScaleY] 只在 `onDrawFrame`（GL 线程）里被写，
     * 而 [clampOffset]（主线程）读它们——限幅只在手势路径（`applyPan` / `applyZoom`）里跑。
     * 于是旋转（`onSurfaceChanged` 改 viewW/viewH）或切到宽高比差异大的视频
     * （[setVideoSize]）之后 fitScale 变小，已存的 offset 超出新 lim，
     * **画面被拖出视口且永不自愈**，用户必须手动双指复位。
     */


    /** 由宿主转发内核 onVideoSizeChanged（旋转 90/270 时宽高比计算交换宽高） */
    fun setVideoSize(w: Int, h: Int, rotation: Int) {
        videoWidth = w
        videoHeight = h
        rotationDegrees = rotation
        // R63 F-5：视频尺寸变化会改变 fitScale → 旧 offset 可能已越界，必须重算并限幅
        effectRenderer.refreshFitScaleAndClamp()
        markDirty()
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
        private var uZoomLoc = 0
        private var uOffsetLoc = 0
        private var uBrightnessLoc = 0
        private var uMirrorLoc = 0
        private var uContrastLoc = 0
        private var uSaturationLoc = 0
        private var uTemperatureLoc = 0
        private var sTextureLoc = 0

        private val stMatrix = FloatArray(16)

        // 2026-11-08 R67：**必须 @Volatile**。R63 F-5 把 computeFitScale 的调用方从"只有 GL
        // 线程"扩到了主线程（refreshFitScaleAndClamp 经 onSurfaceChanged/setVideoSize 触发），
        // 于是这两个字段变成 GL 线程写（onSurfaceChanged）、主线程读，却没有任何可见性保证——
        // 同类的 videoWidth/videoHeight/rotationDegrees 在外部类里都是 @Volatile，唯独这两个不是。
        // 缺了它，主线程可能读到陈旧的宽高 → 用旧视口算出的 fitScale 去钳 offsetX/offsetY，
        // 旋转/分屏后画面被拖出视口且不自愈（正是 F-5 要修的症状，可能以另一种形态复现）。
        @Volatile
        private var viewW = 0

        @Volatile
        private var viewH = 0

        private val quadPos: FloatBuffer = floatArrayOf(
            -1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f,
        ).toGlBuffer()

        private val quadTex: FloatBuffer = floatArrayOf(
            0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f,
        ).toGlBuffer()

        fun existingSurface(): Surface? = surface

        /**
         * R63 F-5：重算 fitScale 并立即重新限幅。
         *
         * [computeFitScale] 只依赖 5 个标量字段，所以主线程也能调——这消除了
         * "fitScale 的唯一写者在 GL 线程"这个跨线程读的结构。
         * 写者收敛到本方法（由 `onSurfaceChanged` 与外层 `setVideoSize` 触发），
         * `onDrawFrame` 只读不写。
         */
        fun refreshFitScaleAndClamp() {
            val s = computeFitScale()
            fitScaleX = s[0]
            fitScaleY = s[1]
            clampOffset()
        }

        /**
         * R63 F-16：释放本 renderer 持有的 GL 侧 native 对象
         * （`SurfaceTexture` 持有 graphic buffer，`Surface` 持有 BufferQueue 生产者端）。
         *
         * 原先 `onSurfaceCreated` 每次都新建这两个对象（含 EGL 上下文丢失重建）
         * 却**没有任何 release**，`onDetachedFromWindow` / `onDestroy` 也没覆写
         * → 每个 Activity 实例泄漏 2 个 native 对象。
         * `Media3ControllerKernel.detachKernel()` 只 `setSurface(null)`，不会 release GL 侧对象。
         *
         * 优先在 GL 线程释放（与对象的使用同一上下文）；已 detach 时 GL 线程不再消费
         * 事件队列，直接在当前线程释放——此时无活着的 GL 消费者，语义一致。
         * 两者都 runCatching：`queueEvent` 在 mGLThread 已置空时会抛 IllegalStateException。
         */
        fun releaseGlObjects() {
            val oldSurface = surface
            val oldSt = st
            surface = null
            st = null
            // 2026-10-13 走查 R-1：唯一调用点 onDetachedFromWindow 在调用前已把 detached
            // 置 true（GLSurfaceView 此时已置空 mGLThread，queueEvent 必抛 ISE）——
            // 原实现的 else 分支（queueEvent 投递）不可达，直接在当前线程释放。
            // Surface/SurfaceTexture.release 无 GL 调用，主线程执行语义一致。
            runCatching { oldSurface?.release() }
            runCatching { oldSt?.release() }
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            program = buildProgram()
            // 着色器编译/链接失败（老驱动、GLES1-only、不支持该扩展）：buildProgram 返回 0。
            // 这里必须提前 return——GLSurfaceView 的 GLThread 不捕获 Renderer 回调抛出的异常，
            // 抛出会直接杀进程。program==0 时不建纹理/SurfaceTexture，滤镜表现为无输出（不崩）。
            if (program == 0) return
            aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTextureCoord")
            uSTMatrixLoc = GLES20.glGetUniformLocation(program, "uSTMatrix")
            uScaleLoc = GLES20.glGetUniformLocation(program, "uScale")
            uZoomLoc = GLES20.glGetUniformLocation(program, "uZoom")
            uOffsetLoc = GLES20.glGetUniformLocation(program, "uOffset")
            uBrightnessLoc = GLES20.glGetUniformLocation(program, "uBrightness")
            uMirrorLoc = GLES20.glGetUniformLocation(program, "uMirror")
            uContrastLoc = GLES20.glGetUniformLocation(program, "uContrast")
            uSaturationLoc = GLES20.glGetUniformLocation(program, "uSaturation")
            uTemperatureLoc = GLES20.glGetUniformLocation(program, "uTemperature")
            sTextureLoc = GLES20.glGetUniformLocation(program, "sTexture")

            // EGL 上下文重建场景：旧纹理 id 已失效，先释放旧 ST 再新建。
            // R51：注意顺序——**先建新的、把字段指向新对象，再释放旧的**。原实现先 release 再赋值，
            // 中间存在一个窗口：主线程此时调 attachKernel/existingSurface() 会拿到**已释放的
            // Surface** 交给内核 → 黑屏。字段是 @Volatile 且只被主线程读，重排后读到的永远是有效对象。
            val oldSt = st
            val oldSurface = surface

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

            // 新对象已就位。旧对象的释放必须发生在"新 Surface 已被内核接管"之后——
            // 旧实现在此直接 release，而换挂动作排在下一轮主线程消息：中间窗口解码器
            // 输出 Surface 已死（BufferQueue abandoned → 一次播放错误/黑屏，不是透明恢复）。
            //
            // R63 F-4 纠正 R62 的两处错误：
            // ① R62 注释称"接管动作的 post 入队早于 queueEvent 执行，顺序天然成立"——**不成立**。
            //    mainHandler 队列与 GLSurfaceView 的 GL 线程事件队列是两个独立队列，
            //    跨线程没有 happens-before；且 GL 线程此刻正空等在事件队列上，
            //    收到 release 任务后几乎立即执行，实际时序反而**更容易**让旧 Surface 先死。
            //    改法：两个动作收进**同一个 mainHandler.post**，先用程序顺序在主线程同步完成
            //    接管，再把释放投递到 GL 线程——不依赖线程调度。
            // ② R62 把 runCatching 包在 queueEvent 的 lambda **内部**，而会抛异常的
            //    queueEvent(...) 调用本身在**外面**：GLSurfaceView.mGLThread 在
            //    onDetachedFromWindow 被置 null，此后调用 queueEvent 抛
            //    IllegalStateException("GLSurfaceView has not been created yet")。
            //    主 Looper 在 onDestroy 返回后仍会处理已入队消息 → 该路径必然崩。
            //    R62 之前此处是裸 release，没有 queueEvent 调用，所以这是新引入的崩溃路径。
            if (attachAction == null) {
                // 滤镜已关，无人接管，保持立即释放（此时不在 GL 线程上下文，但 release 无 GL 调用）
                runCatching { oldSurface?.release() }
                runCatching { oldSt?.release() }
            } else {
                // 必须在 post 真正执行时再读 attachAction，不能把 action 捕获进来——
                // 否则 post 与执行之间若调用了 [deactivate]（用户关滤镜），捕获的旧 action 会把
                // 内核重新挂回本视图的 Surface，而主界面此时显示的是 PlayerView → 黑屏。
                // R51 的这条纪律在重排顺序后依然成立。
                mainHandler.post {
                    // ① 先接管（主线程同步完成，程序顺序保证内核已持有新 Surface）
                    val s = surface
                    if (s != null) runCatching { attachAction?.invoke(s) }
                    // ② 再在 GL 线程释放旧对象；queueEvent 调用本身也要兜住
                    //    （detached 后 GLSurfaceView 已置空 mGLThread，会抛 ISE）
                    if (!detached) {
                        runCatching {
                            queueEvent {
                                runCatching { oldSurface?.release() }
                                runCatching { oldSt?.release() }
                            }
                        }
                    } else {
                        // 已 detach：GL 线程不再消费事件，释放无处投递，直接在此释放
                        // （与"滤镜已关"分支同语义——都没有活着的 GL 消费者）
                        runCatching { oldSurface?.release() }
                        runCatching { oldSt?.release() }
                    }
                }
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewW = width
            viewH = height
            // R63 F-5/F-6：
            // ① 视口尺寸变化会改变 fitScale → 旧 offset 越界（画面拖出视口不自愈），需重算限幅
            // ② 本类走 RENDERMODE_WHEN_DIRTY，viewW/viewH 变了但没人 requestRender，
            //    播放中新帧会自愈，**暂停态下**旋转/分屏后画面停在旧比例
            // 一律 post 回主线程执行，保证 offsetX/offsetY 只有一个写者（主线程）——
            // 直接在 GL 线程调 clampOffset 会让主线程手势与 GL 线程各写一次。
            mainHandler.post {
                refreshFitScaleAndClamp()
                requestRender()
            }
        }

        override fun onDrawFrame(gl: GL10?) {
            if (program == 0) return // 着色器构建失败：降级为不渲染，避免用 0 号 program 触发 GL 错误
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
            // R63 F-5：fitScale 的写者收敛到主线程的 refreshFitScaleAndClamp（由
            // onSurfaceChanged / setVideoSize 触发），GL 线程这里**只读不写**——
            // 两处写同两个字段属于跨线程数据竞争（虽然算出来是同值）。
            // 兜底：若主线程那两次都还没跑过（viewW/viewH 或 videoWidth/Height 全 0，
            // computeFitScale 会返回 1f,1f），把兜底值写回，保持原行为不变。
            if (fitScaleX <= 0f || fitScaleY <= 0f) {
                fitScaleX = scale[0]
                fitScaleY = scale[1]
            }
            GLES20.glUniform2f(uScaleLoc, scale[0], scale[1])
            GLES20.glUniform1f(uZoomLoc, zoom)
            GLES20.glUniform2f(uOffsetLoc, offsetX, offsetY)
            GLES20.glUniform1f(uBrightnessLoc, brightness)
            GLES20.glUniform1f(uMirrorLoc, if (mirror) 1f else 0f)
            GLES20.glUniform1f(uContrastLoc, contrast)
            GLES20.glUniform1f(uSaturationLoc, saturation)
            GLES20.glUniform1f(uTemperatureLoc, temperature)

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
            if (vs == 0 || fs == 0) return 0
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            // attach 后即可 detach/删除 shader 对象，链接已把它们并入 program
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            val status = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                Log.e(TAG, "Effect program link failed: $log")
                return 0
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
                // 不抛异常：GL 线程抛异常会杀进程，返回 0 交由 buildProgram/onSurfaceCreated 降级
                Log.e(TAG, "Effect shader compile failed: $log")
                return 0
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
