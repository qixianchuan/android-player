package com.atomcode.androidplayer

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.media3.ui.PlayerView
import com.atomcode.androidplayer.data.LibraryRepository
import com.atomcode.androidplayer.databinding.ActivityMainBinding
import com.atomcode.androidplayer.kernel.KernelError
import com.atomcode.androidplayer.kernel.KernelMediaSource
import com.atomcode.androidplayer.kernel.KernelPlayer
import com.atomcode.androidplayer.kernel.KernelState
import com.atomcode.androidplayer.kernel.IjkPlayerKernel
import com.atomcode.androidplayer.kernel.Media3ControllerKernel
import com.atomcode.androidplayer.kernel.PlaylistSelectable
import com.atomcode.androidplayer.kernel.SpeedSelectable
import com.atomcode.androidplayer.kernel.TrackSelectable
import com.atomcode.androidplayer.playback.PlaybackPositionStore
import com.atomcode.androidplayer.session.PlaybackSession

/**
 * V0.4：播放运行在 PlaybackService（后台播放/通知栏控制），Activity 经
 * MediaController 驱动（KernelFactory → Media3ControllerKernel，见 06 草案）。
 * - 内核事件经 KernelListener 转发控制器
 * - onStop 保存断点；释放 Controller 后 Service 继续后台播放
 * - PiP：播放中滑回主屏自动进入（autoEnterEnabled 随播放状态更新）
 */
class MainActivity : AppCompatActivity(), PlayerControllerView.Host {

    private lateinit var binding: ActivityMainBinding

    // ---------- 播放会话（R35：内核生命周期/队列/进度缓冲/断点落盘/AB 循环/字幕记忆收口 PlaybackSession） ----------
    private val positionStore by lazy { PlaybackPositionStore(this) }
    private val session by lazy { PlaybackSession(this, positionStore, sessionHost) }

    // R20 收藏
    private val favoritesStore by lazy { com.atomcode.androidplayer.playback.FavoritesStore(this) }

    // 滤镜模式（V0.5）：镜像 + 亮度（GL 渲染管线），开启后画面走 EffectRenderView
    private var effectEnabled = false

    // 小窗悬浮播放（V0.5）：渲染转移到 WindowManager 悬浮窗，播放所有权仍在 PlaybackService
    private var floatMode = false
    private var floatRoot: FrameLayout? = null

    // 小窗拖动状态
    private var floatDownRawX = 0f
    private var floatDownRawY = 0f
    private var floatStartX = 0
    private var floatStartY = 0

    // 播放队列（R11）：UI 侧队列对话框仍读 session.currentPlaylist
    // R18 AB 循环 / R11 进度缓冲：状态由 session 持有，UI 读写经 session

    /** 最近一次本地列表分组结果（本地点选 → 整组队列的定位用） */
    private var lastGrouped: List<Pair<String, List<LibraryRepository.LocalVideo>>> = emptyList()

    // R14 进度缩略图：拖动抽帧器（R32a 起网络流也支持：本地走 MMR、网络走官方 FrameExtractor）
    private val frameFetcher by lazy { com.atomcode.androidplayer.preview.SeekFrameFetcher(this) }

    // R18 截图回调线程桥
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // R15 Cast 投屏：CastContext 无 GMS 时为 null（能力探测）；castMode 下渲染在接收端
    private val castContext: com.google.android.gms.cast.framework.CastContext? by lazy {
        try {
            com.google.android.gms.cast.framework.CastContext.getSharedInstance(this)
        } catch (_: Exception) {
            null
        }
    }
    private var castMode = false

    // R18 AB 循环：状态由 session 持有（R35），UI 面板读写经 session
    private var loopPointA: Long?
        get() = session.loopPointA
        set(v) { session.loopPointA = v }
    private var loopPointB: Long?
        get() = session.loopPointB
        set(v) { session.loopPointB = v }
    private var loopEnabled: Boolean
        get() = session.loopEnabled
        set(v) { session.loopEnabled = v }

    private val sessionManagerListener =
        object : com.google.android.gms.cast.framework.SessionManagerListener<com.google.android.gms.cast.framework.CastSession> {            override fun onSessionStarted(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {
                enterCast()
            }

            override fun onSessionResumed(session: com.google.android.gms.cast.framework.CastSession, wasSuspended: Boolean) {
                enterCast()
            }

            override fun onSessionEnded(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                exitCast()
            }

            override fun onSessionSuspended(session: com.google.android.gms.cast.framework.CastSession, reason: Int) {
                exitCast()
            }

            override fun onSessionStarting(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionStartFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
            override fun onSessionEnding(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionResumeFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
            override fun onSessionResuming(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {}
        }

    private val subtitlePicker =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                session.subtitleUri = uri.toString()
                session.subtitleMimeType = resolveSubtitleMime(uri)
                android.widget.Toast.makeText(this, R.string.subtitle_selected, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

    /** 字幕 MIME 推断（R33 收口到 util/StreamTypes）：系统对 .srt 常返回 text/plain，按扩展名兜底 */
    private fun resolveSubtitleMime(uri: android.net.Uri): String =
        com.atomcode.androidplayer.util.StreamTypes.guessSubtitleMime(
            uri.lastPathSegment,
            contentResolver.getType(uri),
        )

    // ---------- 播放会话（R35）：UI 级回调经 sessionHost 接收，会话级逻辑在 PlaybackSession ----------

    private val sessionHost = object : PlaybackSession.Host {
        override fun onSessionStateChanged(state: KernelState) {
            binding.controllerView.onKernelStateChanged(state)
            if (state == KernelState.ENDED) {
                // ENDED 时历史清理（>95% 规则 + 兜底清）在 PlaybackSession.onStateChanged
                updatePipParams(playing = false)
            } else {
                updatePipParams(playing = state == KernelState.PLAYING)
            }
        }

        override fun onSessionProgress(positionMs: Long, bufferedPercentage: Int) {
            binding.controllerView.onKernelProgress(positionMs, bufferedPercentage)
        }

        override fun onSessionVideoSizeChanged(width: Int, height: Int, rotationDegrees: Int) {
            // 滤镜视图用视频尺寸计算 FIT 缩放（含旋转交换宽高）
            binding.effectView.setVideoSize(width, height, rotationDegrees)
        }

        override fun onSessionError(error: KernelError) {
            // V0.3 先做最小提示；分类重试策略在 V0.4 完善
            android.widget.Toast.makeText(
                this@MainActivity,
                getString(R.string.play_error, error.category.name, error.message ?: ""),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }

        override fun onSessionMediaChanged(mediaId: String?) {
            if (mediaId != null) {
                frameFetcher.bind(mediaId) // R14：列表切换同步重绑抽帧目标
                loadHistory()
            }
        }

        override fun onKernelAttached(kernel: KernelPlayer) {
            attachRender(kernel)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // R30 平台合规（targetSdk 36）：Android 15 起强制 edge-to-edge，
        // windowOptOutEdgeToEdgeEnforcement 已被 API 36 禁用，只能动态避让——
        // 根布局按系统栏 insets 加 padding；全屏沉浸隐藏系统栏时 insets 归零自动还原。
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        binding.btnPlayMp4.setOnClickListener { playUrl(SAMPLE_MP4) }
        binding.btnPlayHls.setOnClickListener { playUrl(SAMPLE_HLS, MIME_HLS) }
        binding.btnPlayDash.setOnClickListener { playUrl(SAMPLE_DASH, MIME_DASH) }

        // 自定义 URL 输入（V0.1 验收收尾）：MIME 按扩展名自动识别
        val urlPlay = {
            val text = binding.etUrl.text.toString().trim()
            if (text.isEmpty()) {
                android.widget.Toast.makeText(this, R.string.url_empty, android.widget.Toast.LENGTH_SHORT).show()
            } else {
                playUrl(text, guessMime(text))
            }
        }
        binding.btnPlayUrl.setOnClickListener { urlPlay() }
        binding.etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                urlPlay()
                true
            } else {
                false
            }
        }

        binding.controllerView.bind(this)
        // 默认解锁：重力感应自动转屏（全屏按钮只切换锁定后的横竖方向）
        applyOrientation()

        setupLocalVideos()
        loadHistory() // 必须在 setupLocalVideos 之后：HistoryAdapter 在那时已挂载
    }

    // 方向锁（V0.2 收尾，SharedPreferences 持久化）
    private val prefs by lazy { getSharedPreferences("player_prefs", MODE_PRIVATE) }
    private var orientationLocked = prefs.getBoolean("orientation_locked", false)

    override val isOrientationLocked: Boolean
        get() = orientationLocked

    override fun onToggleOrientationLock() {
        orientationLocked = !orientationLocked
        prefs.edit().putBoolean("orientation_locked", orientationLocked).apply()
        applyOrientation()
    }

    /** 锁定时锁定当前方向（LOCKED 语义：冻结为锁定瞬间的方向）；解锁时 FULL_SENSOR 重力感应 */
    private fun applyOrientation() {
        requestedOrientation = if (orientationLocked) {
            ActivityInfo.SCREEN_ORIENTATION_LOCKED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    // Host 接口：控制器只读的内核引用（R35 收口 session.kernel）
    override val kernelRef: KernelPlayer?
        get() = session.kernel

    override fun onToggleFullscreen() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    // 外挂字幕选择（07 专题四）：打开系统文件选择器，支持 SRT/WebVTT
    override fun onPickSubtitle() {
        subtitlePicker.launch(
            arrayOf(
                "application/x-subrip",
                "text/vtt",
                "text/plain", // 部分 ROM 把 .srt 识别为 text/plain
            )
        )
    }

    /** 流类型识别（R33 收口到 util/StreamTypes，纯逻辑可单测） */
    private fun guessMime(url: String): String? =
        com.atomcode.androidplayer.util.StreamTypes.guessMime(url)

    // 视频比例切换（V0.5）：循环 resizeMode，Tip 实时反馈当前模式
    override fun onCycleResizeMode() {
        val modes = intArrayOf(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT,
        )
        val names = listOf(
            getString(R.string.ratio_fit),
            getString(R.string.ratio_fill),
            getString(R.string.ratio_zoom),
            getString(R.string.ratio_fixed_width),
            getString(R.string.ratio_fixed_height),
        )
        val current = binding.playerView.resizeMode
        val next = modes.indexOf(current).let { if (it < 0) 0 else (it + 1) % modes.size }
        binding.playerView.resizeMode = modes[next]
        android.widget.Toast.makeText(this, names[next], android.widget.Toast.LENGTH_SHORT).show()
    }

    // 倍速播放（V0.5，06 草案 SpeedSelectable 可选扩展接口）
    override fun onShowSpeedPicker() {
        val speedKernel = session.kernel as? SpeedSelectable
        if (speedKernel == null) {
            android.widget.Toast.makeText(this, R.string.speed_unsupported, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val presets = speedKernel.speedPresets
        val labels = presets.map { "${it}x" }.toTypedArray()
        val current = speedKernel.currentSpeed()
        val checked = presets.indexOfFirst { it == current }.let { if (it < 0) -1 else it }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_speed)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                session.kernel?.setSpeed(presets[which]) // setSpeed 在 KernelPlayer 核心接口（SpeedSelectable 只补查询）
                dialog.dismiss()
            }
            .show()
    }

    // 清晰度/音轨/字幕轨切换（06 草案 TrackSelectable 可选扩展接口）
    override fun onShowTracks() {
        val selectable = session.kernel as? TrackSelectable
        val tracks = selectable?.availableTracks()
        if (tracks.isNullOrEmpty()) {
            android.widget.Toast.makeText(this, R.string.track_empty, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        // 自动 + 各轨道
        val labels = mutableListOf(getString(R.string.track_auto))
        labels.addAll(tracks.map { it.label })
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_tracks)
            .setItems(labels.toTypedArray()) { _, which ->
                // which==0 → 恢复自动；否则按 TrackInfo.index（真实 groups 下标）选中
                selectable.selectTrack(if (which == 0) null else tracks[which - 1].index)
            }
            .show()
    }

    // ---------- 滤镜（V0.5：镜像 + 亮度，GL 渲染管线 render/EffectRenderView） ----------

    override fun onShowEffectPanel() {
        if (!effectEnabled) enableEffect()
        showEffectDialog()
    }

    /** 开启滤镜：画面改走 EffectRenderView（播放中实时切换渲染路径） */
    private fun enableEffect() {
        effectEnabled = true
        val k = session.kernel ?: return
        binding.playerView.visibility = View.GONE
        binding.effectView.visibility = View.VISIBLE
        binding.effectView.onResume()
        binding.effectView.attachKernel { surface -> k.attachSurface(surface) }
    }

    /** 关闭滤镜：回到 PlayerView 常规渲染（内核重新挂 PlayerView 的 Surface） */
    private fun disableEffect() {
        effectEnabled = false
        binding.effectView.deactivate()
        binding.effectView.onPause()
        binding.effectView.visibility = View.GONE
        binding.playerView.visibility = View.VISIBLE
        val k = session.kernel ?: return
        when (k) {
            is Media3ControllerKernel -> k.attachPlayerView(binding.playerView)
            is IjkPlayerKernel -> k.attachPlayerView(binding.playerView)
        }
    }

    private fun showEffectDialog() {
        val panel = layoutInflater.inflate(R.layout.view_effect_panel, null)
        val seek = panel.findViewById<android.widget.SeekBar>(R.id.effectBrightnessSeek)
        val contrastSeek = panel.findViewById<android.widget.SeekBar>(R.id.effectContrastSeek)
        val saturationSeek = panel.findViewById<android.widget.SeekBar>(R.id.effectSaturationSeek)
        val temperatureSeek = panel.findViewById<android.widget.SeekBar>(R.id.effectTemperatureSeek)
        val btnMirror = panel.findViewById<android.widget.Button>(R.id.btnMirror)
        val btnReset = panel.findViewById<android.widget.Button>(R.id.btnResetTransform)
        val btnDisable = panel.findViewById<android.widget.Button>(R.id.btnDisableEffect)

        // 初值回显（0~100/200 刻度 ↔ 各自取值域换算）
        seek.progress = (binding.effectView.currentBrightness() * 100).toInt()
        contrastSeek.progress = ((binding.effectView.currentContrast() - 0.5f) / 1.0f * 100).toInt()
        saturationSeek.progress = (binding.effectView.currentSaturation() / 2f * 200).toInt()
        temperatureSeek.progress = ((binding.effectView.currentTemperature() + 0.5f) / 1.0f * 100).toInt()
        btnMirror.setText(
            if (binding.effectView.isMirror()) R.string.effect_mirror_on else R.string.effect_mirror_off
        )

        seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.effectView.setBrightness(progress / 100f)
            }

            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}

            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })
        contrastSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.effectView.setContrast(0.5f + progress / 100f)
            }

            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}

            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })
        saturationSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.effectView.setSaturation(progress / 100f)
            }

            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}

            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })
        temperatureSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.effectView.setTemperature(progress / 100f - 0.5f)
            }

            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}

            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })
        btnMirror.setOnClickListener {
            val next = !binding.effectView.isMirror()
            binding.effectView.setMirror(next)
            btnMirror.setText(if (next) R.string.effect_mirror_on else R.string.effect_mirror_off)
        }
        btnReset.setOnClickListener { binding.effectView.resetTransform() }

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_effect)
            .setView(panel)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        btnDisable.setOnClickListener {
            disableEffect()
            dialog.dismiss()
        }
    }

    // ---------- 小窗悬浮播放（V0.5，渲染转移方案） ----------

    override fun onShowFloatWindow() {
        if (floatMode) return
        if (!Settings.canDrawOverlays(this)) {
            android.widget.Toast.makeText(this, R.string.float_need_permission, android.widget.Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        if (effectEnabled) {
            android.widget.Toast.makeText(this, R.string.float_effect_conflict, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val k = session.kernel
        if (k == null) {
            android.widget.Toast.makeText(this, R.string.float_not_playing, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        enterFloat(k)
    }

    /** 渲染转移：主界面播放器区让位，内核挂到悬浮窗内的新 PlayerView */
    private fun enterFloat(k: KernelPlayer) {
        floatMode = true
        // 小窗与 PiP 自动进入互斥（都属"离开应用"的画中画形态）
        updatePipParams(playing = k.isPlaying)

        val dm = resources.displayMetrics
        val sizePx = { dp: Int -> (dp * dm.density).toInt() }
        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            val pv = PlayerView(this@MainActivity).apply {
                setUseController(false)
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }
            addView(pv)
        }
        floatRoot = root

        val params = WindowManager.LayoutParams(
            sizePx(320),
            sizePx(180),
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = sizePx(16)
            y = sizePx(96)
        }
        windowManager.addView(root, params)
        root.setOnTouchListener(floatTouchListener)

        // 内核渲染转移（Media3 直接挂 Controller；ijk 从 PlayerView 取 Surface 桥接）
        val floatPv = root.getChildAt(0) as PlayerView
        when (k) {
            is Media3ControllerKernel -> k.attachPlayerView(floatPv)
            is IjkPlayerKernel -> k.attachPlayerView(floatPv)
        }
        binding.playerView.visibility = View.GONE
    }

    /** 返回主界面：移除悬浮窗，内核渲染转回主界面 PlayerView */
    private fun exitFloat() {
        if (!floatMode) return
        floatMode = false
        removeFloatWindow()
        binding.playerView.visibility = View.VISIBLE
        session.kernel?.let { k ->
            when (k) {
                is Media3ControllerKernel -> k.attachPlayerView(binding.playerView)
                is IjkPlayerKernel -> k.attachPlayerView(binding.playerView)
            }
        }
        updatePipParams(playing = session.kernel?.isPlaying == true)
    }

    private fun removeFloatWindow() {
        floatRoot?.let { root ->
            runCatching { windowManager.removeViewImmediate(root) }
            (root.getChildAt(0) as? PlayerView)?.player = null
        }
        floatRoot = null
    }

    /** 小窗触摸：单击返回应用（onResume 统一回归主渲染），拖动移动窗口 */
    private val floatGestureDetector =
        android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                // Activity 若还活着则提到前台，onResume 里 exitFloat
                startActivity(
                    Intent(this@MainActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
                return true
            }
        })

    private val floatTouchListener = View.OnTouchListener { root, event ->
        floatGestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                floatDownRawX = event.rawX
                floatDownRawY = event.rawY
                val params = root.layoutParams as WindowManager.LayoutParams
                floatStartX = params.x
                floatStartY = params.y
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val params = root.layoutParams as WindowManager.LayoutParams
                params.x = floatStartX + (floatDownRawX - event.rawX).toInt() // END 锚点：左拖 x 增大
                params.y = floatStartY + (event.rawY - floatDownRawY).toInt()
                windowManager.updateViewLayout(root, params)
            }
        }
        true
    }

    // ---------- 播放工具面板（R18：AB 循环 / 逐帧 / 截图） ----------

    override fun onShowToolsDialog() {
        val fmt = { ms: Long ->
            val s = ms / 1000
            "%02d:%02d".format(s / 60, s % 60)
        }
        // 动态 actions 列表（EQ 仅 Media3 内核探测后追加）
        data class ToolAction(val label: String, val run: () -> Unit)
        val actions = mutableListOf(
            ToolAction(getString(R.string.tools_set_a) + "（${fmt(kernelRef?.currentPositionMs ?: 0L)}）") { loopPointA = kernelRef?.currentPositionMs },
            ToolAction(getString(R.string.tools_set_b) + "（${fmt(kernelRef?.currentPositionMs ?: 0L)}）") { loopPointB = kernelRef?.currentPositionMs },
            ToolAction(if (loopEnabled) getString(R.string.tools_loop_off) else getString(R.string.tools_loop_on)) { toggleLoop() },
            ToolAction(getString(R.string.tools_loop_clear)) {
                loopPointA = null
                loopPointB = null
                loopEnabled = false
                android.widget.Toast.makeText(this, R.string.tools_loop_off_toast, android.widget.Toast.LENGTH_SHORT).show()
            },
            ToolAction(getString(R.string.tools_frame_back)) { stepFrame(-1) },
            ToolAction(getString(R.string.tools_frame_fwd)) { stepFrame(1) },
            ToolAction(getString(R.string.tools_screenshot)) { saveScreenshot() },
        )
        if (kernelRef is Media3ControllerKernel) {
            actions.add(ToolAction(getString(R.string.tools_equalizer)) { showEqualizerDialog() })
        }
        // R32c：设备静音开关（MuteSelectable 能力探测；ijk 内核不展示）
        (kernelRef as? com.atomcode.androidplayer.kernel.MuteSelectable)?.let { mute ->
            actions.add(
                ToolAction(if (mute.isMuted()) getString(R.string.mute_off) else getString(R.string.mute_on)) {
                    mute.setMuted(!mute.isMuted())
                }
            )
        }
        // R20/R21：收藏与字幕样式并入工具面板
        session.currentMediaId?.let { id ->
            val title = id.substringAfterLast('/').ifBlank { id }
            val favLabel = if (favoritesStore.contains(id)) {
                getString(R.string.favorites_remove)
            } else {
                getString(R.string.favorites_add)
            }
            actions.add(
                ToolAction(favLabel) {
                    if (favoritesStore.contains(id)) {
                        favoritesStore.remove(id)
                        android.widget.Toast.makeText(this, R.string.favorites_removed, android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        favoritesStore.add(id, title)
                        android.widget.Toast.makeText(this, R.string.favorites_add, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
        actions.add(ToolAction(getString(R.string.subtitle_style)) { showSubtitleStyleDialog() })
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_tools)
            .setItems(actions.map { it.label }.toTypedArray()) { dialog, which ->
                actions[which].run()
                dialog.dismiss()
            }
            .show()
    }

    private fun toggleLoop() {
        val a = loopPointA
        val b = loopPointB
        if (loopEnabled) {
            loopEnabled = false
            android.widget.Toast.makeText(this, R.string.tools_loop_off_toast, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (a == null || b == null || a >= b) {
            android.widget.Toast.makeText(this, R.string.tools_loop_need_ab, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        loopEnabled = true
        android.widget.Toast.makeText(this, R.string.tools_loop_on_toast, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 逐帧步进：按 25fps 近似（40ms），步进前自动暂停 */
    private fun stepFrame(direction: Int) {
        val k = session.kernel ?: return
        k.pause()
        val step = 40L * direction
        val target = (k.currentPositionMs + step).coerceIn(0L, (k.durationMs - 1).coerceAtLeast(0L))
        k.seekTo(target)
        if (direction > 0) {
            android.widget.Toast.makeText(this, R.string.tools_frame_hint, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 截图：PixelCopy（API 26+）从窗口复制播放区域——SurfaceView/GLSurfaceView
     * （滤镜模式）通吃，字幕 overlay 一并截到；保存走 MediaStore（Android 10+ 免权限）。
     */
    private fun saveScreenshot() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q || castMode || floatMode) {
            android.widget.Toast.makeText(this, R.string.tools_screenshot_failed, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val targetView = if (effectEnabled) binding.effectView else binding.playerView
        if (targetView.width <= 0 || targetView.height <= 0) {
            android.widget.Toast.makeText(this, R.string.tools_screenshot_failed, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val loc = IntArray(2)
        targetView.getLocationOnScreen(loc)
        val bounds = android.graphics.Rect(loc[0], loc[1], loc[0] + targetView.width, loc[1] + targetView.height)
        val dest = android.graphics.Bitmap.createBitmap(targetView.width, targetView.height, android.graphics.Bitmap.Config.ARGB_8888)
        val listener = object : PixelCopy.OnPixelCopyFinishedListener {
            override fun onPixelCopyFinished(copyResult: Int) {
                if (copyResult == PixelCopy.SUCCESS) {
                    saveBitmapToGallery(dest)
                } else {
                    android.widget.Toast.makeText(this@MainActivity, R.string.tools_screenshot_failed, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        PixelCopy.request(window, bounds, dest, listener, mainHandler)
    }

    private fun saveBitmapToGallery(bitmap: android.graphics.Bitmap) {
        val name = "androidplayer_${System.currentTimeMillis()}.jpg"
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AndroidPlayer")
            }
        }
        try {
            val uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) throw IllegalStateException("insert failed")
            contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
            }
            android.widget.Toast.makeText(this, R.string.tools_screenshot_saved, android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, R.string.tools_screenshot_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 内容生态（V0.8：R20 收藏 / R21 字幕样式 / R22 搜索） ----------

    /** 收藏管理：收藏/取消当前 + 已收藏列表点选二级操作 */
    private fun showFavoritesDialog() {
        val favs = favoritesStore.all()
        data class Act(val label: String, val run: () -> Unit)
        val acts = mutableListOf<Act>()
        session.currentMediaId?.let { id ->
            val title = id.substringAfterLast('/').ifBlank { id }
            if (favoritesStore.contains(id)) {
                acts.add(Act(getString(R.string.favorites_remove)) {
                    favoritesStore.remove(id)
                    android.widget.Toast.makeText(this, R.string.favorites_removed, android.widget.Toast.LENGTH_SHORT).show()
                })
            } else {
                acts.add(Act(getString(R.string.favorites_add)) { favoritesStore.add(id, title) })
            }
        }
        favs.forEach { f ->
            acts.add(Act("▶ ${f.title}") {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle(f.title)
                    .setItems(
                        arrayOf(
                            getString(R.string.favorites_play),
                            getString(R.string.favorites_remove),
                        )
                    ) { d, which ->
                        when (which) {
                            0 -> playUrl(f.mediaId)
                            1 -> {
                                favoritesStore.remove(f.mediaId)
                                android.widget.Toast.makeText(this, R.string.favorites_removed, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        d.dismiss()
                    }
                    .show()
            })
        }
        if (acts.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.favorites_none, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_favorites)
            .setItems(acts.map { it.label }.toTypedArray()) { dialog, which ->
                acts[which].run()
                dialog.dismiss()
            }
            .show()
    }

    /** 应用持久化的字幕样式（R21）：Media3 延迟无官方 API（查证见 07 专题十四），样式可调 */
    private fun applySubtitleStyle() {
        val prefs = getSharedPreferences("subtitle_style", MODE_PRIVATE)
        val size = prefs.getFloat("size", 18f)
        val colorIdx = prefs.getInt("color", 0)
        val bgOn = prefs.getBoolean("bg", true)
        val colors = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFF00.toInt(), 0xFF66FFFF.toInt())
        val bg = if (bgOn) 0x66000000.toInt() else 0x00000000
        binding.playerView.subtitleView?.apply {
            setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
            setStyle(
                androidx.media3.ui.CaptionStyleCompat(
                    /* foregroundColor = */ colors[colorIdx.coerceIn(0, colors.lastIndex)],
                    /* backgroundColor = */ bg,
                    /* windowColor = */ 0,
                    /* edgeType = */ androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE,
                    /* edgeColor = */ 0,
                    /* typeface = */ null,
                )
            )
        }
    }

    /** 字幕样式面板（R21）：大小滑杆 + 颜色三选 + 背景开关，实时应用并持久化 */
    private fun showSubtitleStyleDialog() {
        val prefs = getSharedPreferences("subtitle_style", MODE_PRIVATE)
        val colors = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFF00.toInt(), 0xFF66FFFF.toInt())
        val colorNames = arrayOf("白色", "黄色", "青色")
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val sizeLabel = android.widget.TextView(this).apply { textSize = 12f }
        fun refreshLabel(size: Float) { sizeLabel.text = getString(R.string.subtitle_size) + " ${size.toInt()}sp" }
        val sizeSeek = android.widget.SeekBar(this).apply {
            max = 32 - 12
            progress = prefs.getFloat("size", 18f).toInt() - 12
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val size = (progress + 12).toFloat()
                    prefs.edit().putFloat("size", size).apply()
                    refreshLabel(size)
                    applySubtitleStyle()
                }

                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}

                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        container.addView(sizeLabel)
        container.addView(sizeSeek)
        val bgSwitch = android.widget.Switch(this).apply {
            text = getString(R.string.subtitle_bg)
            isChecked = prefs.getBoolean("bg", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("bg", checked).apply()
                applySubtitleStyle()
            }
        }
        container.addView(bgSwitch)

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.subtitle_style)
            .setView(container)
            .setSingleChoiceItems(colorNames, prefs.getInt("color", 0)) { dialog, which ->
                prefs.edit().putInt("color", which).apply()
                applySubtitleStyle()
                dialog.dismiss()
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
        refreshLabel(prefs.getFloat("size", 18f))
    }

    /** 收藏/字幕样式入口并入工具面板（R20/R21） */

    /** 均衡器（R19）：Equalizer 挂应用级 audioSessionId，逐频段 SeekBar */
    private fun showEqualizerDialog() {
        val eq = com.atomcode.androidplayer.audio.AudioFx.engine(this)
        if (eq == null) {
            android.widget.Toast.makeText(this, R.string.eq_unsupported, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val range = eq.bandLevelRange // [min, max] milliBel，通常 -1500~1500
        val numBands = eq.numberOfBands.toInt()

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val enableSwitch = android.widget.Switch(this).apply {
            text = getString(R.string.eq_enable)
            isChecked = eq.enabled
            setOnCheckedChangeListener { _, checked -> eq.enabled = checked }
        }
        container.addView(enableSwitch)

        for (band in 0 until numBands) {
            val freqMilliHz = eq.getCenterFreq(band.toShort())
            val freqLabel = if (freqMilliHz >= 1_000_000) "${freqMilliHz / 1_000_000}kHz" else "${freqMilliHz / 1000}Hz"
            val levelLabel = android.widget.TextView(this).apply {
                textSize = 12f
                text = "$freqLabel  ${eq.getBandLevel(band.toShort()).toInt() / 100}dB"
            }
            val seek = android.widget.SeekBar(this).apply {
                max = range[1].toInt() - range[0].toInt()
                progress = eq.getBandLevel(band.toShort()).toInt() - range[0].toInt()
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val level = (progress + range[0]).toShort()
                        eq.setBandLevel(band.toShort(), level)
                        levelLabel.text = "$freqLabel  ${level.toInt() / 100}dB"
                    }

                    override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}

                    override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
                })
            }
            container.addView(levelLabel)
            container.addView(seek)
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.tools_equalizer)
            .setView(container)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ---------- 画中画 PiP（V0.4，专题依据 docs/learning/07 专题三） ----------

    /**
     * autoEnterEnabled 要尽早、随播放参数变化更新（07 专题三坑清单）：
     * 播放中滑回主屏自动进 PiP；暂停态不自动进入。
     */
    private fun updatePipParams(playing: Boolean) {
        if (!supportsPip()) return
        if (floatMode) return // 小窗模式下禁用 PiP 自动进入（互斥）
        val params = android.app.PictureInPictureParams.Builder()
            .setAutoEnterEnabled(playing)
            .build()
        // setPictureInPictureParams 需 API 26+；supportsPip 已含版本判断
        setPictureInPictureParamsCompat(params)
    }

    private fun setPictureInPictureParamsCompat(params: android.app.PictureInPictureParams) {
        // autoEnterEnabled 需要 API 26+（supportsPip 已含系统特性判断）
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            setPictureInPictureParams(params)
        }
    }

    private fun supportsPip(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
        val pm = packageManager
        return pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // PiP 模式：隐藏控制层与操作按钮，只留画面；恢复时切回
        val uiVisible = !isInPictureInPictureMode
        binding.controllerView.visibility = if (uiVisible) View.VISIBLE else View.GONE
        binding.sourceBar.visibility = if (uiVisible) View.VISIBLE else View.GONE
        binding.localHeader.visibility = if (uiVisible) View.VISIBLE else View.GONE
        binding.localList.visibility = if (uiVisible) View.VISIBLE else View.GONE
    }

    private fun playUrl(url: String, mimeType: String? = null) {
        // R35：内核生命周期/断点/字幕/历史落盘全部收口 PlaybackSession（渲染经 onKernelAttached 回调）
        session.playUrl(url, mimeType)
    }

    /** 渲染挂载（playUrl / playPlaylist 共用）：滤镜模式走 EffectRenderView，常规挂 PlayerView */
    private fun attachRender(k: KernelPlayer) {
        if (effectEnabled) {
            binding.playerView.visibility = View.GONE
            binding.effectView.visibility = View.VISIBLE
            binding.effectView.onResume()
            binding.effectView.attachKernel { surface -> k.attachSurface(surface) }
        } else {
            when (k) {
                is Media3ControllerKernel -> k.attachPlayerView(binding.playerView)
                is IjkPlayerKernel -> k.attachPlayerView(binding.playerView)
            }
        }
    }

    // ---------- 播放队列（R11，服务 V0.6 连播） ----------

    override fun onShowPlaylist() {
        val ps = session.kernel as? PlaylistSelectable
        if (ps == null || ps.itemCount <= 1) {
            android.widget.Toast.makeText(this, R.string.playlist_empty, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val cur = ps.currentIndex
        val labels = session.currentPlaylist.mapIndexed { i, s ->
            val title = s.uri.substringAfterLast('/').ifBlank { s.uri }
            if (i == cur) "▶ $title" else "   $title"
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_playlist)
            .setItems(labels.toTypedArray()) { dialog, which ->
                if (which != cur) ps.selectIndex(which) // SEEK 语义，onMediaItemChanged 统一落盘旧项
                dialog.dismiss()
            }
            .show()
    }

    override fun onPreviousMediaItem() {
        (session.kernel as? PlaylistSelectable)?.previous()
    }

    override fun onNextMediaItem() {
        (session.kernel as? PlaylistSelectable)?.next()
    }

    // —— 双指缩放平移（R12）：仅滤镜模式作用于 EffectRenderView ——

    override fun onEffectZoom(factor: Float) {
        if (effectEnabled) binding.effectView.applyZoom(factor)
    }

    override fun onEffectPan(dxNorm: Float, dyNorm: Float) {
        if (effectEnabled) binding.effectView.applyPan(dxNorm, dyNorm)
    }

    // —— 进度缩略图预览（R14/R32a）：本地 MMR / 网络流官方 FrameExtractor，代数防过期 ——

    override fun onSeekPreviewStart(): Boolean = frameFetcher.isReady

    override fun onSeekPreviewRequest(positionMs: Long) {
        frameFetcher.fetch(positionMs) { bitmap ->
            binding.controllerView.setSeekPreviewBitmap(bitmap)
        }
    }

    override fun onSeekPreviewEnd() {
        // 浮窗已由控制器隐藏；fetcher 保持绑定以便下次拖动复用，切媒体时统一重绑
    }

    // ---------- Cast 投屏（R15，第三内核模型） ----------

    override fun onShowCastDialog() {
        val ctx = castContext
        if (ctx == null) {
            android.widget.Toast.makeText(this, R.string.cast_unsupported, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val selector = androidx.mediarouter.media.MediaRouteSelector.Builder()
            .addControlCategory(
                com.google.android.gms.cast.CastMediaControlIntent.categoryForCast(
                    com.google.android.gms.cast.CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
                )
            )
            .build()
        androidx.mediarouter.app.MediaRouteChooserDialogFragment().apply {
            routeSelector = selector
        }.show(supportFragmentManager, "cast_chooser")
    }

    /** 会话建立：本地内核暂停并断开，切换到 CastKernel（第三内核）重投当前网络流（R35 收口 session.castToCurrentStream） */
    private fun enterCast() {
        if (castMode) return
        val uri = session.currentMediaId
        if (uri == null || !uri.startsWith("http")) {
            // 接收端拿不到手机本地 content:// 文件
            android.widget.Toast.makeText(this, R.string.cast_local_only, android.widget.Toast.LENGTH_LONG).show()
            castContext?.sessionManager?.endCurrentSession(true)
            return
        }
        castMode = true
        kernelRef?.pause() // 防双声：本地先停
        session.castToCurrentStream(uri)
        binding.playerView.visibility = View.GONE
        android.widget.Toast.makeText(this, R.string.cast_connected, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 会话结束：切回本地内核，从断点恢复当前流 */
    private fun exitCast() {
        if (!castMode) return
        castMode = false
        releaseKernel()
        binding.playerView.visibility = View.VISIBLE
        session.currentMediaId?.let { playUrl(it) } // 从断点续播回本地
    }

    // ---------- 离线下载（R13，服务 V0.6） ----------

    override fun onDownloadCurrent() {
        val id = session.currentMediaId
        if (id == null) {
            android.widget.Toast.makeText(this, R.string.download_none, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (com.atomcode.androidplayer.offline.OfflineStore.download(this, id) != null) {
            android.widget.Toast.makeText(this, R.string.download_exists, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val title = id.substringAfterLast('/').ifBlank { id }
        val request = com.atomcode.androidplayer.offline.OfflineStore.buildRequest(id, title)
        androidx.media3.exoplayer.offline.DownloadService.sendAddDownload(
            this,
            com.atomcode.androidplayer.offline.PlayerDownloadService::class.java,
            request,
            /* foreground = */ false,
        )
        android.widget.Toast.makeText(this, R.string.download_added, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 下载管理：全量任务快照 → 点选弹出对应操作（状态相关：暂停/恢复/播放/删除） */
    private fun showDownloadsDialog() {
        val list = com.atomcode.androidplayer.offline.OfflineStore.downloads(this)
        if (list.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.download_none, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { d ->
            val title = com.atomcode.androidplayer.offline.OfflineStore.titleOf(d)
            val suffix = when (d.state) {
                androidx.media3.exoplayer.offline.Download.STATE_DOWNLOADING ->
                    "下载中 ${d.percentDownloaded.toInt()}%"
                androidx.media3.exoplayer.offline.Download.STATE_QUEUED -> "排队"
                androidx.media3.exoplayer.offline.Download.STATE_STOPPED -> "已暂停 ${d.percentDownloaded.toInt()}%"
                androidx.media3.exoplayer.offline.Download.STATE_COMPLETED -> "已完成"
                androidx.media3.exoplayer.offline.Download.STATE_FAILED -> "失败"
                androidx.media3.exoplayer.offline.Download.STATE_REMOVING -> "删除中"
                androidx.media3.exoplayer.offline.Download.STATE_RESTARTING -> "等待恢复"
                else -> "未知"
            }
            "[$suffix] $title"
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.downloads_manage)
            .setItems(labels.toTypedArray()) { dialog, which ->
                showDownloadActions(list[which])
                dialog.dismiss()
            }
            .show()
    }

    private fun showDownloadActions(download: androidx.media3.exoplayer.offline.Download) {
        val id = download.request.id
        val actions = buildList {
            when (download.state) {
                androidx.media3.exoplayer.offline.Download.STATE_DOWNLOADING,
                androidx.media3.exoplayer.offline.Download.STATE_QUEUED,
                -> add(R.string.download_action_pause to "pause")

                androidx.media3.exoplayer.offline.Download.STATE_STOPPED,
                androidx.media3.exoplayer.offline.Download.STATE_RESTARTING,
                -> add(R.string.download_action_resume to "resume")

                androidx.media3.exoplayer.offline.Download.STATE_COMPLETED ->
                    add(R.string.download_action_play to "play")
            }
            add(R.string.download_action_delete to "delete")
        }
        val labels = actions.map { getString(it.first) }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(com.atomcode.androidplayer.offline.OfflineStore.titleOf(download))
            .setItems(labels) { dialog, which ->
                when (actions[which].second) {
                    "pause" -> androidx.media3.exoplayer.offline.DownloadService.sendPauseDownloads(
                        this, com.atomcode.androidplayer.offline.PlayerDownloadService::class.java, false,
                    )

                    "resume" -> androidx.media3.exoplayer.offline.DownloadService.sendResumeDownloads(
                        this, com.atomcode.androidplayer.offline.PlayerDownloadService::class.java, false,
                    )

                    "play" -> playUrl(id)

                    "delete" -> androidx.media3.exoplayer.offline.DownloadService.sendRemoveDownload(
                        this, com.atomcode.androidplayer.offline.PlayerDownloadService::class.java, id, false,
                    )
                }
                dialog.dismiss()
            }
            .show()
    }

    /** 建立队列并起播（本地文件夹整组连播的入口） */
    private fun playPlaylist(sources: List<KernelMediaSource>, startIndex: Int) {
        // R35：队列建立与首项历史记录收口 PlaybackSession（渲染经 onKernelAttached 回调）
        session.playPlaylist(sources, startIndex)
    }

    /** 本地视频点选 → 所在文件夹整组作为队列（按当前排序），从点选项起播 */
    private fun onLocalVideoClick(v: LibraryRepository.LocalVideo) {
        val group = lastGrouped.firstOrNull { it.first == v.folder }?.second ?: listOf(v)
        val sources = group.map { item ->
            KernelMediaSource(
                uri = item.uri,
                // 仅起播项带断点（切换项从头播，两内核行为一致，见 PlaylistSelectable 约定）
                startPositionMs = if (item.uri == v.uri) positionStore.get(item.uri) else 0L,
            )
        }
        val startIndex = group.indexOfFirst { it.uri == v.uri }.coerceAtLeast(0)
        playPlaylist(sources, startIndex)
    }

    // ---------- 本地视频库（V0.3：MediaStore 扫描；V0.5：文件夹分组 + 排序；R34：数据层收口 LibraryRepository） ----------

    /** 排序模式循环顺序（点"排序"按钮循环切换）；模型与比较逻辑在 LibraryRepository.SortMode */
    private var sortMode = LibraryRepository.SortMode.NAME

    private fun setupLocalVideos() {
        binding.btnRefreshLocal.setOnClickListener {
            if (!hasReadPermission()) {
                requestReadPermission()
            } else {
                loadLocalVideos()
            }
        }
        binding.btnSortLocal.setOnClickListener { cycleSortMode() }
        binding.localList.layoutManager = LinearLayoutManager(this)
        binding.localList.adapter = VideoAdapter { v -> onLocalVideoClick(v) }

        // 播放历史（轮 C）：点选续播 / 清空（清全部断点+历史）
        binding.historyList.layoutManager = LinearLayoutManager(this)
        binding.historyList.adapter = HistoryAdapter { mediaId -> playUrl(mediaId) }
        binding.btnClearHistory.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setMessage(R.string.history_clear_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    positionStore.clearAll()
                    loadHistory()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        // 缓存管理（轮 D，01 R4：SimpleCache 记账与驱逐）
        updateCacheInfo()
        binding.btnClearCache.setOnClickListener {
            com.atomcode.androidplayer.playback.PlaybackCache.clearAll()
            updateCacheInfo()
            android.widget.Toast.makeText(this, R.string.cache_cleared, android.widget.Toast.LENGTH_SHORT).show()
        }
        // 下载管理（R13）：全量任务列表 + 状态相关操作
        binding.btnDownloads.setOnClickListener { showDownloadsDialog() }
        // R20 收藏管理
        binding.btnFavorites.setOnClickListener { showFavoritesDialog() }
        // R21：应用持久化的字幕样式
        applySubtitleStyle()
        // R22 本地库搜索
        binding.etSearchLocal.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                loadLocalVideos()
            }
        })
    }

    /** 已用缓存大小（SimpleCache.cacheSize 增量记账，O(1)） */
    private fun updateCacheInfo() {
        val mb = com.atomcode.androidplayer.playback.PlaybackCache.currentSizeBytes() / (1024.0 * 1024.0)
        binding.cacheInfo.text = getString(R.string.cache_size, mb)
    }

    private fun loadHistory() {
        val entries = positionStore.allHistory()
        (binding.historyList.adapter as? HistoryAdapter)?.submit(
            entries.takeIf { it.isNotEmpty() }
                ?: listOf(PlaybackPositionStore.HistoryEntry("", getString(R.string.history_empty), 0L, 0L))
        )
    }

    /** 排序模式循环：名称 → 大小 → 时长 → 名称，按钮文字同步更新后重排 */
    private fun cycleSortMode() {
        sortMode = when (sortMode) {
            LibraryRepository.SortMode.NAME -> LibraryRepository.SortMode.SIZE
            LibraryRepository.SortMode.SIZE -> LibraryRepository.SortMode.DURATION
            LibraryRepository.SortMode.DURATION -> LibraryRepository.SortMode.NAME
        }
        binding.btnSortLocal.setText(sortModeLabelRes(sortMode))
        loadLocalVideos()
    }

    /** SortMode → 按钮文案（UI 层关注点，留在 Activity） */
    private fun sortModeLabelRes(mode: LibraryRepository.SortMode): Int = when (mode) {
        LibraryRepository.SortMode.NAME -> R.string.local_sort_name
        LibraryRepository.SortMode.SIZE -> R.string.local_sort_size
        LibraryRepository.SortMode.DURATION -> R.string.local_sort_duration
    }

    private fun hasReadPermission(): Boolean =
        checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestReadPermission() {
        requestPermissions(arrayOf(android.Manifest.permission.READ_MEDIA_VIDEO), REQ_PERMISSION)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSION && grantResults.firstOrNull() ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            loadLocalVideos()
        }
    }

    private fun loadLocalVideos() {
        // R22：搜索过滤（R34 起扫描+过滤收口 LibraryRepository）
        val query = binding.etSearchLocal.text?.toString()?.trim().orEmpty()
        val list = LibraryRepository.loadLocalVideos(this, query)
        // 分组排序纯逻辑（R34 收口 LibraryRepository.groupAndSort，纳入测试网）
        val grouped = LibraryRepository.groupAndSort(list, sortMode)
        (binding.localList.adapter as? VideoAdapter)?.submit(grouped)
        lastGrouped = grouped // R11：缓存分组结果，本地点选整组连播时定位用
    }

    /** 播放历史 Adapter（轮 C）：单行显示 标题 + 断点位置 + 观看时间 */
    private class HistoryAdapter(
        private val onClick: (String) -> Unit,
    ) : RecyclerView.Adapter<HistoryAdapter.VH>() {

        private val items = mutableListOf<PlaybackPositionStore.HistoryEntry>()

        fun submit(list: List<PlaybackPositionStore.HistoryEntry>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(
                LayoutInflater.from(parent.context)
                    .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
            ).also { vh ->
                // TV 焦点适配：列表行获得遥控器焦点时高亮
                vh.text.setBackgroundResource(R.drawable.list_row_focus)
            }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = items[position]
            val text = holder.text
            if (e.mediaId.isBlank()) {
                // 空态占位行
                text.text = e.title
                text.isEnabled = false
                text.setOnClickListener(null)
                text.setPadding(32, 24, 32, 24)
                return
            }
            val posSec = e.positionMs / 1000
            text.text = "${e.title}（断点 ${posSec / 60}:${"%02d".format(posSec % 60)}）"
            text.setPadding(32, 16, 32, 16)
            text.isEnabled = true
            text.setOnClickListener { onClick(e.mediaId) }
        }

        override fun getItemCount(): Int = items.size
    }

    /** 列表行：文件夹头 或 视频（分组浏览模型） */
    private sealed class Row {
        data class Folder(val name: String) : Row()
        data class Video(val item: LibraryRepository.LocalVideo) : Row()
    }

    private class VideoAdapter(
        private val onClick: (LibraryRepository.LocalVideo) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val rows = mutableListOf<Row>()

        fun submit(grouped: List<Pair<String, List<LibraryRepository.LocalVideo>>>) {
            rows.clear()
            grouped.forEach { (folder, videos) ->
                if (videos.isNotEmpty()) {
                    rows.add(Row.Folder(folder))
                    videos.forEach { rows.add(Row.Video(it)) }
                }
            }
            notifyDataSetChanged()
        }

        class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Folder) TYPE_FOLDER else TYPE_VIDEO

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(
                LayoutInflater.from(parent.context)
                    .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
            ).also { vh ->
                // TV 焦点适配：列表行获得遥控器焦点时高亮
                vh.text.setBackgroundResource(R.drawable.list_row_focus)
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val text = (holder as VH).text
            when (val row = rows[position]) {
                is Row.Folder -> {
                    text.text = "📁 ${row.name}"
                    text.setPadding(32, 24, 32, 12)
                    text.isEnabled = false
                    text.setOnClickListener(null)
                }
                is Row.Video -> {
                    val v = row.item
                    val meta = formatMeta(v)
                    text.text = if (meta.isEmpty()) v.name else "${v.name}（$meta）"
                    text.setPadding(64, 16, 32, 16)
                    text.isEnabled = true
                    text.setOnClickListener { onClick(v) }
                }
            }
        }

        private fun formatMeta(v: LibraryRepository.LocalVideo): String {
            val parts = mutableListOf<String>()
            if (v.durationMs > 0) {
                val totalSec = v.durationMs / 1000
                parts.add("%02d:%02d".format(totalSec / 60, totalSec % 60))
            }
            if (v.sizeBytes > 0) {
                val mb = v.sizeBytes / (1024.0 * 1024.0)
                parts.add(if (mb >= 1024) "%.2fGB".format(mb / 1024) else "%.1fMB".format(mb))
            }
            return parts.joinToString(" · ")
        }

        override fun getItemCount(): Int = rows.size

        private companion object {
            const val TYPE_FOLDER = 0
            const val TYPE_VIDEO = 1
        }
    }

    // ---------- TV 焦点适配（V0.5）：遥控器媒体键 + 确认键播放控制 ----------

    /**
     * 触发路径：视图未消费的按键才落到 Activity（方向键通常被焦点导航消费，
     * 不会走到这里）。播放器区 focusable，焦点落在上面时：OK 键 = 播放/暂停。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val k = session.kernel ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (k.isPlaying) k.pause() else k.play()
            KeyEvent.KEYCODE_MEDIA_PLAY -> k.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> k.pause()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> k.seekTo(k.currentPositionMs + 10_000L)
            KeyEvent.KEYCODE_MEDIA_REWIND -> k.seekTo((k.currentPositionMs - 10_000L).coerceAtLeast(0L))
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (k.isPlaying) k.pause() else k.play()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        // 解除控制器绑定，避免持有 View 泄漏
        binding.controllerView.unbind()
        // R14：释放抽帧资源（MMR 内部持文件句柄）
        frameFetcher.release()
        // 小窗存活期间 Activity 被销毁（如用户划掉任务）：移除悬浮窗，
        // Media3 播放交 Service 继续（音频+通知）；ijk 无 Service 随之停止
        if (floatMode) {
            floatMode = false
            removeFloatWindow()
        }
        // 兜底释放（正常路径 onStop 已释放，幂等）
        releaseKernel()
    }

    override fun onStop() {
        super.onStop()
        // 官方模式：会话监听随 onStart/onStop 注册注销
        castContext?.sessionManager?.removeSessionManagerListener(
            sessionManagerListener,
            com.google.android.gms.cast.framework.CastSession::class.java,
        )
        // 小窗/Cast 模式：渲染已被外部接管，不断开（否则小窗黑屏/投屏断流）
        if (floatMode || castMode) return
        // 退出前落盘当前进度（07 专题二：onStop 节点保存 currentPosition；R35 收口 session.saveProgressNow）
        session.saveProgressNow()
        // 释放 Controller 但不销毁 Service：播放转入后台继续（07 专题一），
        // 返回 App 后重新点选即从断点恢复
        releaseKernel()
    }

    override fun onStart() {
        super.onStart()
        // R15：Cast 会话监听（官方 onStart 注册 / onStop 注销模式）
        castContext?.sessionManager?.addSessionManagerListener(
            sessionManagerListener,
            com.google.android.gms.cast.framework.CastSession::class.java,
        )
    }

    override fun onResume() {
        super.onResume()
        // 滤镜 GL 渲染线程随 Activity 前后台启停
        if (effectEnabled) binding.effectView.onResume()
        // 从小窗返回应用：回归主界面渲染
        if (floatMode) exitFloat()
    }

    override fun onPause() {
        super.onPause()
        if (effectEnabled) binding.effectView.onPause()
    }

    /** 释放内核（R35 收口 session.releaseKernel；onStop 小窗/Cast 模式不释放的判定留在 UI 层） */
    private fun releaseKernel() {
        session.releaseKernel()
    }

    companion object {
        // docs/learning/05 §A 公开测试流
        private const val SAMPLE_MP4 =
            "https://storage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
        private const val SAMPLE_HLS = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
        private const val SAMPLE_DASH =
            "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd"

        private const val MIME_HLS = "application/x-mpegURL"
        private const val MIME_DASH = "application/dash+xml"

        private const val REQ_PERMISSION = 1001
    }
}
