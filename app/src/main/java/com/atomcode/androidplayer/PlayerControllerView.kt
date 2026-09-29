package com.atomcode.androidplayer

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import com.atomcode.androidplayer.kernel.KernelPlayer
import com.atomcode.androidplayer.kernel.KernelState
import com.atomcode.androidplayer.kernel.SpeedSelectable
import java.util.Locale

/**
 * V0.2 自定义控制器（实现要点来自 docs/learning/03 R6 小结）：
 * - 单击显隐控制栏 / 双击播放暂停
 * - 水平滑快进快退（首滑定方向，抬起才 seek）
 * - 左半屏上下滑调亮度、右半屏调音量
 * - V0.3 起改依赖 KernelPlayer 抽象（不再直接依赖 ExoPlayer）；
 *   进度轮询已收口到内核层（onProgressChanged），本类只消费事件
 * - 全屏切换（横竖屏由 Activity 处理 configChanges）
 */
class PlayerControllerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Host {
        val kernelRef: KernelPlayer?
        fun onToggleFullscreen()
        fun onPickSubtitle()
        fun onShowTracks()
        fun onCycleResizeMode()
        fun onShowSpeedPicker()
        fun onToggleOrientationLock()
        val isOrientationLocked: Boolean
        fun onShowEffectPanel()
        fun onShowFloatWindow()
        fun onShowPlaylist()
        fun onPreviousMediaItem()
        fun onNextMediaItem()
        fun onDownloadCurrent()
        fun onShowCastDialog()
        fun onShowToolsDialog()

        /** R14 拖动预览：开始拖动进度条。返回当前媒体是否支持抽帧预览 */
        fun onSeekPreviewStart(): Boolean

        /** R14 拖动预览：请求目标位置抽帧（宿主异步回 setSeekPreviewBitmap） */
        fun onSeekPreviewRequest(positionMs: Long)

        /** R14 拖动预览：结束（宿主可做资源回收） */
        fun onSeekPreviewEnd()

        /** 双指缩放（R12）：相对因子，滤镜模式下作用于 EffectRenderView */
        fun onEffectZoom(factor: Float)

        /** 双指平移（R12）：视图归一化位移（x 右正、y 上正） */
        fun onEffectPan(dxNorm: Float, dyNorm: Float)
    }

    private var host: Host? = null

    private val gestureTip: TextView
    private val bottomBar: View
    private val btnPlayPause: TextView
    private val seekBar: SeekBar
    private val timeText: TextView
    private val btnFullscreen: TextView
    private val btnSubtitle: TextView
    private val btnTracks: TextView
    private val btnRatio: TextView
    private val btnSpeed: TextView
    private val btnLock: TextView
    private val btnTouchLock: TextView
    private val btnEffect: TextView
    private val btnFloat: TextView
    private val btnPlaylist: TextView
    private val btnPrev: TextView
    private val btnNext: TextView
    private val btnDownload: TextView
    private val btnCast: TextView
    private val btnTools: TextView
    private val previewOverlay: View
    private val previewImage: android.widget.ImageView
    private val previewTime: TextView

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var controlsVisible = true
    private var seeking = false          // 用户正在拖动进度条（SeekBar 或手势）
    private var pendingGestureSeek = -1L // 手势滑动目标位置，抬起才生效

    // 触控锁（V0.2 收尾）：锁定后拦截一切触摸防误触，双击解锁
    private var touchLocked = false

    // R14 进度缩略图预览：本次拖动是否启用（按媒体类型能力探测）
    private var seekPreviewing = false

    // R17 长按临时倍速：按住 2x，抬起恢复；滑动开始即让位（避免组合手势语义混乱）
    private var longPressBoost = false
    private var savedSpeed = 1.0f
    private val tipDismissRunnable = Runnable { gestureTip.visibility = GONE }

    // 双指缩放平移（R12）：multiTouch 期间屏蔽单指手势（单击/双击/滑动）
    private var multiTouch = false
    private var lastMultiX = 0f
    private var lastMultiY = 0f

    private val scaleGestureDetector = android.view.ScaleGestureDetector(
        context,
        object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (factor != 1f) host?.onEffectZoom(factor)
                return true
            }
        }
    )

    // 手势状态
    private var firstTouch = false
    private var changePosition = false
    private var changeBrightness = false
    private var changeVolume = false
    private var startBrightness = -1f
    private var startVolume = 0

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (touchLocked) {
                // 锁定态：单击只切换解锁提示的显隐
                gestureTip.visibility = if (gestureTip.visibility == VISIBLE) GONE else VISIBLE
                gestureTip.text = context.getString(R.string.ctrl_touch_locked_hint)
            } else {
                toggleControls()
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (touchLocked) {
                unlock()
                return true
            }
            if (longPressBoost) return true // 长按倍速期间忽略双击
            val k = host?.kernelRef ?: return true
            val duration = k.durationMs
            when {
                // R17 双击区域化：左 1/3 快退、右 1/3 快进、中间播放/暂停（直播退化为暂停）
                duration > 0 && e.x < width / 3f -> {
                    k.seekTo((k.currentPositionMs - 10_000L).coerceAtLeast(0L))
                    showTransientTip(context.getString(R.string.gesture_seek_back))
                }
                duration > 0 && e.x > width * 2f / 3f -> {
                    k.seekTo((k.currentPositionMs + 10_000L).coerceAtMost(duration))
                    showTransientTip(context.getString(R.string.gesture_seek_fwd))
                }
                else -> if (k.isPlaying) k.pause() else k.play()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            // R17 长按临时倍速：点播有效（直播追不上窗口无意义），抬起恢复 / 滑动让位
            if (touchLocked || multiTouch || longPressBoost) return
            val k = host?.kernelRef ?: return
            val selectable = k as? SpeedSelectable ?: return
            if (k.durationMs <= 0) return
            savedSpeed = selectable.currentSpeed()
            k.setSpeed(2f)
            longPressBoost = true
            showTransientTip(context.getString(R.string.gesture_boost_2x))
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float,
        ): Boolean {
            if (touchLocked) return false // 锁定态屏蔽全部手势
            return this@PlayerControllerView.handleScroll(e1, e2)
        }
    })

    init {
        inflate(context, R.layout.view_player_controller, this)
        gestureTip = findViewById(R.id.gestureTip)
        bottomBar = findViewById(R.id.bottomBar)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        seekBar = findViewById(R.id.seekBar)
        timeText = findViewById(R.id.timeText)
        btnFullscreen = findViewById(R.id.btnFullscreen)
        btnSubtitle = findViewById(R.id.btnSubtitle)
        btnTracks = findViewById(R.id.btnTracks)
        btnRatio = findViewById(R.id.btnRatio)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnLock = findViewById(R.id.btnLock)
        btnTouchLock = findViewById(R.id.btnTouchLock)
        btnEffect = findViewById(R.id.btnEffect)
        btnFloat = findViewById(R.id.btnFloat)
        btnPlaylist = findViewById(R.id.btnPlaylist)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnDownload = findViewById(R.id.btnDownload)
        btnCast = findViewById(R.id.btnCast)
        btnTools = findViewById(R.id.btnTools)
        previewOverlay = findViewById(R.id.previewOverlay)
        previewImage = findViewById(R.id.previewImage)
        previewTime = findViewById(R.id.previewTime)

        btnPlayPause.setOnClickListener { togglePlayPause() }
        btnFullscreen.setOnClickListener { host?.onToggleFullscreen() }
        btnSubtitle.setOnClickListener { host?.onPickSubtitle() }
        btnTracks.setOnClickListener { host?.onShowTracks() }
        btnRatio.setOnClickListener { host?.onCycleResizeMode() }
        btnSpeed.setOnClickListener { host?.onShowSpeedPicker() }
        btnLock.setOnClickListener {
            host?.onToggleOrientationLock()
            updateLockText()
        }
        btnTouchLock.setOnClickListener { lock() }
        btnEffect.setOnClickListener { host?.onShowEffectPanel() }
        btnFloat.setOnClickListener { host?.onShowFloatWindow() }
        btnPlaylist.setOnClickListener { host?.onShowPlaylist() }
        btnPrev.setOnClickListener { host?.onPreviousMediaItem() }
        btnNext.setOnClickListener { host?.onNextMediaItem() }
        btnDownload.setOnClickListener { host?.onDownloadCurrent() }
        btnCast.setOnClickListener { host?.onShowCastDialog() }
        btnTools.setOnClickListener { host?.onShowToolsDialog() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    updateTimeText(progress.toLong(), host?.kernelRef?.durationMs ?: 0L)
                    if (seekPreviewing) {
                        // R14：拖动中实时更新浮窗时间/位置，并请求该位置抽帧（宿主侧节流+防过期）
                        updatePreviewPosition(progress, sb.max)
                        previewTime.text = formatTime(progress.toLong())
                        host?.onSeekPreviewRequest(progress.toLong())
                    }
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                seeking = true
                // R14：能力探测——本地媒体才显示抽帧预览浮窗
                seekPreviewing = host?.onSeekPreviewStart() == true
                if (seekPreviewing) {
                    previewTime.text = formatTime(sb.progress.toLong())
                    previewOverlay.visibility = VISIBLE
                    updatePreviewPosition(sb.progress, sb.max)
                }
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
                if (seekPreviewing) {
                    seekPreviewing = false
                    previewOverlay.visibility = GONE
                    host?.onSeekPreviewEnd()
                }
                host?.kernelRef?.seekTo(sb.progress.toLong())
            }
        })
    }

    /** 浮窗跟随拖动位置水平移动（thumb 近似中心，clamp 视图边界） */
    private fun updatePreviewPosition(progress: Int, max: Int) {
        if (max <= 0 || previewOverlay.width <= 0) {
            // 首次显示时宽度未测量，layout 完成后再定位
            previewOverlay.post { updatePreviewPosition(progress, max) }
            return
        }
        val thumbX = seekBar.left + (progress.toFloat() / max) * seekBar.width
        previewOverlay.translationX = (thumbX - previewOverlay.width / 2f)
            .coerceIn(0f, (width - previewOverlay.width).toFloat())
    }

    /** 宿主抽帧完成回调（R14） */
    fun setSeekPreviewBitmap(bitmap: android.graphics.Bitmap?) {
        if (bitmap != null) previewImage.setImageBitmap(bitmap)
    }

    fun bind(host: Host) {
        this.host = host
        updateLockText()
    }

    /** 锁按钮文字跟随 Host 状态（bind 时同步一次，点击后由 onToggle 再调） */
    private fun updateLockText() {
        val locked = host?.isOrientationLocked ?: false
        btnLock.setText(if (locked) R.string.ctrl_locked else R.string.ctrl_unlocked)
    }

    fun unbind() {
        host = null
    }

    // ---------- 控制栏显隐 ----------

    private fun toggleControls() {
        controlsVisible = !controlsVisible
        bottomBar.visibility = if (controlsVisible) VISIBLE else GONE
    }

    // ---------- 触控锁（V0.2 收尾） ----------

    /** 锁定：隐藏控制栏，拦截一切触摸（含手势/按钮），双击解锁 */
        private fun lock() {
            touchLocked = true
            controlsVisible = false
            bottomBar.visibility = GONE
            // R63 E-05：锁定时清掉未落地的滑动手势目标。否则"手指 A 滑动置位 → 手指 B 点锁"
            // 这条时序里，即便 ACTION_UP 分支补了 !touchLocked 守卫，
            // 这个脏值也会留到下次解锁后被别的逻辑读到。属"记忆坑"（multiTouch 显式复位）的同款。
            pendingGestureSeek = -1
            longPressBoost = false
            gestureTip.text = context.getString(R.string.ctrl_touch_locked_hint)
            gestureTip.visibility = VISIBLE
        }


    private fun unlock() {
        touchLocked = false
        gestureTip.visibility = GONE
        controlsVisible = true
        bottomBar.visibility = VISIBLE
    }

    // ---------- 瞬时提示（R17：双击 seek / 长按倍速，800ms 自动消失） ----------

    private fun showTransientTip(text: String) {
        gestureTip.removeCallbacks(tipDismissRunnable)
        gestureTip.text = text
        gestureTip.visibility = VISIBLE
        gestureTip.postDelayed(tipDismissRunnable, 800)
    }

    private fun cancelSpeedBoost() {
        if (!longPressBoost) return
        // setSpeed 在 KernelPlayer 核心接口（SpeedSelectable 只补查询），勿在扩展接口上调
        host?.kernelRef?.setSpeed(savedSpeed)
        longPressBoost = false
        gestureTip.removeCallbacks(tipDismissRunnable)
        gestureTip.visibility = GONE
    }

    // ---------- 播放控制 ----------

    private fun togglePlayPause() {
        host?.kernelRef?.let { k ->
            if (k.isPlaying) k.pause() else k.play()
        }
    }

    /** 由宿主转发内核状态事件（KernelListener 回调落在本类方法上） */
    fun onKernelStateChanged(state: KernelState) {
        lastState = state
        updatePlayPauseIcon(state)
        if (state == KernelState.ENDED) {
            // 播完弹出控制栏（触控锁定态除外：避免解锁提示被控制栏顶掉）
            if (!controlsVisible && !touchLocked) toggleControls()
        }
    }

    // R16 直播语义：IDLE/PREPARING 阶段 duration 未知属正常，不算直播
    private var lastState = KernelState.IDLE

    private fun updatePlayPauseIcon(state: KernelState = KernelState.IDLE) {
        val playing = state == KernelState.PLAYING ||
            (state == KernelState.IDLE && host?.kernelRef?.isPlaying == true)
        btnPlayPause.text = context.getString(if (playing) R.string.ctrl_pause else R.string.ctrl_play)
    }

    // ---------- 进度（内核层轮询收口，这里只消费 onProgressChanged） ----------

    /** 由宿主转发内核进度事件 */
    fun onKernelProgress(positionMs: Long, bufferedPercentage: Int) {
        if (seeking) return
        val duration = host?.kernelRef?.durationMs ?: 0L
        if (duration > 0) {
            seekBar.isEnabled = true
            seekBar.max = duration.toInt()
            seekBar.progress = positionMs.toInt()
            // R45：seekBar.max 是毫秒值，超过约 5.96 小时的媒体 ×100 会溢出 Int（负缓冲条），
            // 故用 Long 运算后再收敛
            seekBar.secondaryProgress = (bufferedPercentage.toLong() * seekBar.max / 100L).toInt()
            updateTimeText(positionMs, duration)
        } else if (isLiveStream()) {
            // R16 直播语义：无总时长（C.TIME_UNSET → 0），seek 无意义，显示直播徽标
            seekBar.isEnabled = false
            seekBar.progress = 0
            seekBar.secondaryProgress = 0
            timeText.text = context.getString(R.string.live_badge)
        }
        // IDLE/PREPARING 阶段的 duration==0 不渲染直播徽标（起播瞬间的时间未知态）
    }

    /** 直播判定：进入播放生命周期但始终无时长（点播流起播后会拿到 duration） */
    private fun isLiveStream(): Boolean = when (lastState) {
        KernelState.BUFFERING, KernelState.READY, KernelState.PLAYING, KernelState.PAUSED -> true
        else -> false
    }

    private fun updateTimeText(positionMs: Long, durationMs: Long) {
        timeText.text = context.getString(
            R.string.ctrl_time,
            formatTime(positionMs), formatTime(durationMs)
        )
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    // ---------- 手势（docs/learning/03 R6 §②） ----------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // R12：缩放手势检测全程喂事件（多指时由它接管，onScale 回调宿主）
        // R62：触控锁定态不喂——旧实现漏守，锁定下双指缩放/平移仍可误触画面，
        // 与 lock()"拦截一切触摸（含手势）"的宣称矛盾（GestureDetector 各回调均有守卫，唯独这条旁路）
        if (!touchLocked) scaleGestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    multiTouch = true
                    lastMultiX = (event.getX(0) + event.getX(1)) / 2f
                    lastMultiY = (event.getY(0) + event.getY(1)) / 2f
                    // 取消进行中的单指状态（滑动手势目标、提示条）
                    pendingGestureSeek = -1
                    gestureTip.visibility = GONE
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // 多指期间某根手指抬起：pointerCount 含即将抬起的那一点，
                // <=2 表示抬起后只剩一根（或更少），退回单指通道；否则保持多指态。
                // 缺这段复位会让 multiTouch 永真 → 单击/双击/长按/滑动永久失效（R51 走查）。
                if (event.pointerCount <= 2) multiTouch = false
            }
            MotionEvent.ACTION_DOWN -> {
                firstTouch = true
                changePosition = false
                changeBrightness = false
                changeVolume = false
                startBrightness = currentWindowBrightness()
                startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
            MotionEvent.ACTION_MOVE -> {
                if (multiTouch && event.pointerCount >= 2 && !touchLocked) {
                    // 双指中点位移 → 平移（视图归一化；屏幕 y 向下，NDC y 向上故取负）
                    val cx = (event.getX(0) + event.getX(1)) / 2f
                    val cy = (event.getY(0) + event.getY(1)) / 2f
                    host?.onEffectPan((cx - lastMultiX) / width, (lastMultiY - cy) / height)
                    lastMultiX = cx
                    lastMultiY = cy
                }
            }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    multiTouch = false // 结束手势：位移/双指缩放/双击/长按/CANCEL 时都走这条收尾
                    if (pendingGestureSeek >= 0) {
                        // R63 E-05：补 !touchLocked 守卫。R62 的 D9 守住了 scaleDetector 喂事件
                        // 与双指平移，却漏了本分支——而 pendingGestureSeek 正是由**已守卫**的
                        // onScroll/slideToChangePosition 置位的，lock() 也不清它。
                        // 触发路径：手指 A 横向滑动置位 → 手指 B 点触控锁（bottomBar 锁定后才隐藏，
                        // 此刻仍可点）→ A 抬起 → 锁定态仍执行一次 seek。
                        // 与"锁定后拦截一切触摸"的宣称矛盾。
                        if (!touchLocked) host?.kernelRef?.seekTo(pendingGestureSeek)
                        pendingGestureSeek = -1
                    }

                if (longPressBoost) cancelSpeedBoost() // R17：抬起恢复原速
                if (!touchLocked) {
                    // 锁定态下 gestureTip 是常驻解锁提示，不随 UP 隐藏
                    gestureTip.removeCallbacks(tipDismissRunnable)
                    gestureTip.visibility = GONE
                }
                firstTouch = false
            }
        }
        // 双指期间不喂单指手势检测（避免误触发单击/双击/滑动）
        if (!multiTouch) gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleScroll(
        e1: MotionEvent?,
        e2: MotionEvent,
    ): Boolean {
        val down = e1 ?: return true
        val k = host?.kernelRef ?: return true
        val duration = k.durationMs
        if (duration <= 0) return true // 直播流不提供滑动手势

        if (firstTouch) {
            // 首滑定方向：水平位移占优 → 调进度；否则按半屏分亮度/音量
            changePosition = Math.abs(e2.x - down.x) > Math.abs(e2.y - down.y)
            if (!changePosition) {
                changeVolume = e2.x > width / 2f
                changeBrightness = !changeVolume
            }
            // R17：滑动开始即取消长按倍速（组合手势让位，语义单一化）
            cancelSpeedBoost()
            firstTouch = false
        }

        val deltaY = down.y - e2.y
        when {
            changePosition -> slideToChangePosition(e2.x - down.x, duration)
            changeBrightness -> slideToChangeBrightness(deltaY)
            changeVolume -> slideToChangeVolume(deltaY)
        }
        return true
    }

    private fun slideToChangePosition(deltaX: Float, duration: Long) {
        val current = host?.kernelRef?.currentPositionMs ?: return
        // 全屏宽划完 ≈ 120 秒（R6 实测 dkplayer 映射）
        val target = (current + deltaX / width * SLIDE_SEEK_RANGE_MS).toLong()
            .coerceIn(0L, duration)
        pendingGestureSeek = target
        gestureTip.visibility = VISIBLE
        gestureTip.text = context.getString(
            R.string.ctrl_seek_tip,
            formatTime(target), signOffset(target, current)
        )
    }

    private fun signOffset(target: Long, current: Long): String {
        val diff = (target - current) / 1000
        return if (diff >= 0) "+${diff}s" else "${diff}s"
    }

    private fun slideToChangeBrightness(deltaY: Float) {
        val activity = context as? Activity ?: return
        val window: Window = activity.window
        val current = if (startBrightness < 0f) 0.5f else startBrightness
        val brightness = (current + deltaY * 2f / height).coerceIn(0f, 1f)
        window.attributes = window.attributes.apply { screenBrightness = brightness }
        gestureTip.visibility = VISIBLE
        gestureTip.text = context.getString(
            R.string.ctrl_brightness_tip, (brightness * 100).toInt()
        )
    }

    private fun slideToChangeVolume(deltaY: Float) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = (startVolume + deltaY * 2f / height * max).toInt().coerceIn(0, max)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        gestureTip.visibility = VISIBLE
        gestureTip.text = context.getString(
            R.string.ctrl_volume_tip, target * 100 / max
        )
    }

    private fun currentWindowBrightness(): Float {
        val activity = context as? Activity ?: return -1f
        return activity.window.attributes.screenBrightness
    }

    // 不拦截：子 View（按钮/进度条）正常消费自己的触摸；
    // 空白区无子 View 消费时事件落到本类 onTouchEvent，手势照常工作。
    // 触控锁定态则拦截一切事件（子按钮/进度条全部失效），仅保留双击解锁
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = touchLocked

    companion object {
        private const val SLIDE_SEEK_RANGE_MS = 120_000f
    }
}
