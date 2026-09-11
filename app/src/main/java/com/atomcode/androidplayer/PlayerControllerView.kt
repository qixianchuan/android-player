package com.atomcode.androidplayer

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Player
import java.util.Locale

/**
 * V0.2 自定义控制器（实现要点全部来自 docs/learning/03 R6 小结）：
 * - 单击显隐控制栏 / 双击播放暂停
 * - 水平滑快进快退（首滑定方向，抬起才 seek）
 * - 左半屏上下滑调亮度、右半屏调音量
 * - 进度条 500ms 主线程轮询
 * - 全屏切换（横竖屏由 Activity 处理 configChanges）
 */
class PlayerControllerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Host {
        val player: ExoPlayer?
        fun onToggleFullscreen()
    }

    private var host: Host? = null

    private val gestureTip: TextView
    private val bottomBar: View
    private val btnPlayPause: TextView
    private val seekBar: SeekBar
    private val timeText: TextView
    private val btnFullscreen: TextView

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val handler = Handler(Looper.getMainLooper())
    private var progressRunnable: Runnable? = null

    private var controlsVisible = true
    private var seeking = false          // 用户正在拖动进度条（SeekBar 或手势）
    private var pendingGestureSeek = -1L // 手势滑动目标位置，抬起才生效

    // 手势状态
    private var firstTouch = false
    private var changePosition = false
    private var changeBrightness = false
    private var changeVolume = false
    private var startBrightness = -1f
    private var startVolume = 0

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            toggleControls()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            host?.player?.let { p ->
                if (p.isPlaying) p.pause() else p.play()
            }
            return true
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float,
        ): Boolean {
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

        btnPlayPause.setOnClickListener { togglePlayPause() }
        btnFullscreen.setOnClickListener { host?.onToggleFullscreen() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) updateTimeText(progress.toLong(), host?.player?.duration ?: 0L)
            }

            override fun onStartTrackingTouch(sb: SeekBar) { seeking = true }

            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
                host?.player?.seekTo(sb.progress.toLong())
            }
        })
    }

    fun bind(host: Host) {
        this.host = host
        startProgressPolling()
        updatePlayPauseIcon()
    }

    fun unbind() {
        host = null
        stopProgressPolling()
    }

    // ---------- 控制栏显隐 ----------

    private fun toggleControls() {
        controlsVisible = !controlsVisible
        bottomBar.visibility = if (controlsVisible) VISIBLE else GONE
    }

    // ---------- 播放控制 ----------

    private fun togglePlayPause() {
        host?.player?.let { p ->
            if (p.isPlaying) p.pause() else p.play()
        }
    }

    fun onPlayerStateChanged() {
        updatePlayPauseIcon()
    }

    private fun updatePlayPauseIcon() {
        val playing = host?.player?.isPlaying == true
        btnPlayPause.text = context.getString(if (playing) R.string.ctrl_pause else R.string.ctrl_play)
    }

    // ---------- 进度轮询（docs/learning/02 §3.2：不靠回调，主线程 500ms 轮询） ----------

    private fun startProgressPolling() {
        stopProgressPolling()
        val runnable = object : Runnable {
            override fun run() {
                val p = host?.player
                if (p != null && !seeking) {
                    val duration = p.duration.coerceAtLeast(0L)
                    val position = p.currentPosition.coerceIn(0L, duration)
                    if (duration > 0) {
                        seekBar.max = duration.toInt()
                        seekBar.progress = position.toInt()
                        seekBar.secondaryProgress = p.bufferedPosition.toInt()
                    }
                    updateTimeText(position, duration)
                }
                updatePlayPauseIcon()
                handler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
        progressRunnable = runnable
        handler.post(runnable)
    }

    private fun stopProgressPolling() {
        progressRunnable?.let { handler.removeCallbacks(it) }
        progressRunnable = null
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
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                firstTouch = true
                changePosition = false
                changeBrightness = false
                changeVolume = false
                startBrightness = currentWindowBrightness()
                startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pendingGestureSeek >= 0) {
                    host?.player?.seekTo(pendingGestureSeek)
                    pendingGestureSeek = -1
                }
                gestureTip.visibility = GONE
                firstTouch = false
            }
        }
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleScroll(
        e1: MotionEvent?,
        e2: MotionEvent,
    ): Boolean {
        val down = e1 ?: return true
        val p = host?.player ?: return true
        val duration = p.duration
        if (duration <= 0) return true // 直播流不提供滑动手势

        if (firstTouch) {
            // 首滑定方向：水平位移占优 → 调进度；否则按半屏分亮度/音量
            changePosition = Math.abs(e2.x - down.x) > Math.abs(e2.y - down.y)
            if (!changePosition) {
                changeVolume = e2.x > width / 2f
                changeBrightness = !changeVolume
            }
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
        val current = host?.player?.currentPosition ?: return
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
    // 空白区无子 View 消费时事件落到本类 onTouchEvent，手势照常工作
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = false

    companion object {
        private const val POLL_INTERVAL_MS = 500L
        private const val SLIDE_SEEK_RANGE_MS = 120_000f
    }
}
