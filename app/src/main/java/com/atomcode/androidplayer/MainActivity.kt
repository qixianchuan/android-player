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
import com.atomcode.androidplayer.databinding.ActivityMainBinding
import com.atomcode.androidplayer.kernel.KernelError
import com.atomcode.androidplayer.kernel.KernelFactory
import com.atomcode.androidplayer.kernel.KernelListener
import com.atomcode.androidplayer.kernel.KernelMediaSource
import com.atomcode.androidplayer.kernel.KernelPlayer
import com.atomcode.androidplayer.kernel.KernelState
import com.atomcode.androidplayer.kernel.IjkPlayerKernel
import com.atomcode.androidplayer.kernel.Media3ControllerKernel
import com.atomcode.androidplayer.kernel.PlaylistSelectable
import com.atomcode.androidplayer.kernel.SpeedSelectable
import com.atomcode.androidplayer.kernel.TrackSelectable
import com.atomcode.androidplayer.playback.PlaybackPositionStore

/**
 * V0.4：播放运行在 PlaybackService（后台播放/通知栏控制），Activity 经
 * MediaController 驱动（KernelFactory → Media3ControllerKernel，见 06 草案）。
 * - 内核事件经 KernelListener 转发控制器
 * - onStop 保存断点；释放 Controller 后 Service 继续后台播放
 * - PiP：播放中滑回主屏自动进入（autoEnterEnabled 随播放状态更新）
 */
class MainActivity : AppCompatActivity(), PlayerControllerView.Host {

    private lateinit var binding: ActivityMainBinding

    private var kernel: KernelPlayer? = null

    // 断点续播（07 专题二）：mediaId 主键持久化
    private val positionStore by lazy { PlaybackPositionStore(this) }
    private var currentMediaId: String? = null

    // R20 收藏
    private val favoritesStore by lazy { com.atomcode.androidplayer.playback.FavoritesStore(this) }

    // 外挂字幕（07 专题四）：选一次记住，下次播放自动带上；再次选择替换
    private var subtitleUri: String? = null
    private var subtitleMimeType: String? = null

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

    // 播放队列（R11）：UI 侧持有当前列表（队列对话框/切换落盘用），内核经 PlaylistSelectable 驱动
    private var currentPlaylist: List<KernelMediaSource> = emptyList()

    /** 列表切换时旧项进度的内存缓冲：transition 后 currentPosition 已指向新项，
     *  靠进度轮询的最新值在切换瞬间落盘（mediaId -> (position, duration)） */
    private val progressBuffer = mutableMapOf<String, Pair<Long, Long>>()

    /** 最近一次本地列表分组结果（本地点选 → 整组队列的定位用） */
    private var lastGrouped: List<Pair<String, List<LocalVideo>>> = emptyList()

    // R14 进度缩略图：拖动抽帧器（仅本地资源启用，网络流降级为纯时间提示）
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

    // R18 AB 循环：a/b 为循环区间（ms），null = 未设置；判定挂 500ms 进度轮询
    private var loopPointA: Long? = null
    private var loopPointB: Long? = null
    private var loopEnabled = false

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
                subtitleUri = uri.toString()
                subtitleMimeType = resolveSubtitleMime(uri)
                android.widget.Toast.makeText(this, R.string.subtitle_selected, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

    /** 字幕 MIME 推断：系统对 .srt 常返回 text/plain（无法被 Media3 解析为字幕），按扩展名兜底 */
    private fun resolveSubtitleMime(uri: android.net.Uri): String {
        val fromSystem = contentResolver.getType(uri)
        if (fromSystem != null && fromSystem != "text/plain") return fromSystem
        return when (uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()) {
            "vtt", "webvtt" -> androidx.media3.common.MimeTypes.TEXT_VTT
            else -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP // srt 及未知扩展默认 SRT
        }
    }

    private val kernelListener = object : KernelListener {
        override fun onStateChanged(state: KernelState) {
            binding.controllerView.onKernelStateChanged(state)
            if (state == KernelState.ENDED) {
                // 播完：store.save 会按 >95% 规则清记录，这里显式清一次兜底。
                // 列表模式且还有下一项时不清（中间项的 AUTO 切换不该清当前项记录）
                val ps = kernel as? PlaylistSelectable
                val hasMore = ps != null && ps.currentIndex < ps.itemCount - 1
                if (!hasMore) {
                    currentMediaId?.let { positionStore.clear(it) }
                }
            }
            updatePipParams(playing = state == KernelState.PLAYING)
        }

        override fun onProgressChanged(positionMs: Long, bufferedPercentage: Int) {
            binding.controllerView.onKernelProgress(positionMs, bufferedPercentage)
            // R14：轮询值进内存缓冲，列表切换瞬间据此落盘旧项断点
            currentMediaId?.let { id ->
                progressBuffer[id] = positionMs to (kernelRef?.durationMs ?: 0L)
            }
            // R18：A-B 循环判定（轮询粒度 500ms，B 点最多越界半秒，预览场景可接受）
            val a = loopPointA
            val b = loopPointB
            if (loopEnabled && a != null && b != null && positionMs >= b) {
                kernel?.seekTo(a)
            }
        }

        override fun onVideoSizeChanged(width: Int, height: Int, rotationDegrees: Int) {
            // 滤镜视图用视频尺寸计算 FIT 缩放（含旋转交换宽高）
            binding.effectView.setVideoSize(width, height, rotationDegrees)
        }

        override fun onMediaItemChanged(index: Int) {
            // R11 列表切换：先落盘旧项断点，再更新当前项与历史记录
            val oldId = currentMediaId
            if (oldId != null) {
                progressBuffer[oldId]?.let { (pos, dur) -> positionStore.save(oldId, pos, dur) }
            }
            val source = currentPlaylist.getOrNull(index) ?: return
            currentMediaId = source.uri
            positionStore.saveMeta(source.uri, source.uri.substringAfterLast('/').ifBlank { source.uri })
            // R14：列表切换同步重绑抽帧目标
            frameFetcher.bind(source.uri)
            loadHistory()
        }

        override fun onError(error: KernelError) {
            // V0.3 先做最小提示；分类重试策略在 V0.4 完善
            android.widget.Toast.makeText(
                this@MainActivity,
                getString(R.string.play_error, error.category.name, error.message ?: ""),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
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

    // Host 接口：控制器只读的内核引用
    override val kernelRef: KernelPlayer?
        get() = kernel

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

    /** 流类型识别（01 文档：M3U8→HLS / MPD→DASH / 其余按 MP4 走） */
    private fun guessMime(url: String): String? {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") -> MIME_HLS
            path.endsWith(".mpd") -> MIME_DASH
            else -> null // 无 MIME 时 Media3 按 URI 探测（MP4 直链够用）
        }
    }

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
        val speedKernel = kernel as? SpeedSelectable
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
                kernel?.setSpeed(presets[which]) // setSpeed 在 KernelPlayer 核心接口（SpeedSelectable 只补查询）
                dialog.dismiss()
            }
            .show()
    }

    // 清晰度/音轨/字幕轨切换（06 草案 TrackSelectable 可选扩展接口）
    override fun onShowTracks() {
        val selectable = kernel as? TrackSelectable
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
        val k = kernel ?: return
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
        val k = kernel ?: return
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
        val k = kernel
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
        kernel?.let { k ->
            when (k) {
                is Media3ControllerKernel -> k.attachPlayerView(binding.playerView)
                is IjkPlayerKernel -> k.attachPlayerView(binding.playerView)
            }
        }
        updatePipParams(playing = kernel?.isPlaying == true)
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
        // R20/R21：收藏与字幕样式并入工具面板
        currentMediaId?.let { id ->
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
        val k = kernel ?: return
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
        currentMediaId?.let { id ->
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
        releaseKernel()
        val k = KernelFactory.create(this)
        k.setListener(kernelListener)
        kernel = k
        // 断点续播：读上次位置，>0 则从断点起播
        val startPos = positionStore.get(url)
        val source = KernelMediaSource(
            uri = url,
            mimeType = mimeType,
            startPositionMs = startPos,
            subtitleUri = subtitleUri,
            subtitleMimeType = subtitleMimeType,
        )
        currentPlaylist = listOf(source) // 单项列表：transition 回调统一更新 currentMediaId
        frameFetcher.bind(url) // R14：抽帧目标重绑（本地资源才生效）
        attachRender(k)
        // MediaController 连接 Service 是异步的，kernel 内部已做 pending 暂存，UI 层无需感知
        k.prepare(source)
        k.play()
        // 播放历史：记标题与最后观看时间（title 取 URI 末段，07 专题二主键=mediaId）
        positionStore.saveMeta(url, url.substringAfterLast('/').ifBlank { url })
        loadHistory()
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
        val ps = kernel as? PlaylistSelectable
        if (ps == null || ps.itemCount <= 1) {
            android.widget.Toast.makeText(this, R.string.playlist_empty, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val cur = ps.currentIndex
        val labels = currentPlaylist.mapIndexed { i, s ->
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
        (kernel as? PlaylistSelectable)?.previous()
    }

    override fun onNextMediaItem() {
        (kernel as? PlaylistSelectable)?.next()
    }

    // —— 双指缩放平移（R12）：仅滤镜模式作用于 EffectRenderView ——

    override fun onEffectZoom(factor: Float) {
        if (effectEnabled) binding.effectView.applyZoom(factor)
    }

    override fun onEffectPan(dxNorm: Float, dyNorm: Float) {
        if (effectEnabled) binding.effectView.applyPan(dxNorm, dyNorm)
    }

    // —— 进度缩略图预览（R14）：MMR 后台抽帧，代数防过期 ——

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

    /** 会话建立：本地内核暂停并断开，切换到 CastKernel（第三内核）重投当前网络流 */
    private fun enterCast() {
        if (castMode) return
        val uri = currentMediaId
        if (uri == null || !uri.startsWith("http")) {
            // 接收端拿不到手机本地 content:// 文件
            android.widget.Toast.makeText(this, R.string.cast_local_only, android.widget.Toast.LENGTH_LONG).show()
            castContext?.sessionManager?.endCurrentSession(true)
            return
        }
        castMode = true
        kernelRef?.pause() // 防双声：本地先停
        releaseKernel()
        val ck = com.atomcode.androidplayer.kernel.CastKernel(this)
        ck.setListener(kernelListener)
        kernel = ck
        binding.playerView.visibility = View.GONE
        // 重投当前流（带断点）；播放进度事件经 kernelListener 回流控制器
        ck.prepare(
            KernelMediaSource(
                uri = uri,
                startPositionMs = positionStore.get(uri),
            )
        )
        android.widget.Toast.makeText(this, R.string.cast_connected, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 会话结束：切回本地内核，从断点恢复当前流 */
    private fun exitCast() {
        if (!castMode) return
        castMode = false
        releaseKernel()
        binding.playerView.visibility = View.VISIBLE
        currentMediaId?.let { playUrl(it) } // 从断点续播回本地
    }

    // ---------- 离线下载（R13，服务 V0.6） ----------

    override fun onDownloadCurrent() {
        val id = currentMediaId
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
        releaseKernel()
        val k = KernelFactory.create(this)
        k.setListener(kernelListener)
        kernel = k
        currentPlaylist = sources
        currentMediaId = sources.getOrNull(startIndex)?.uri // transition 回调会再校准
        attachRender(k)
        val ps = k as? PlaylistSelectable
        if (ps != null) {
            ps.setPlaylist(sources, startIndex)
        } else {
            // 内核无列表能力（理论不可达：双内核均已实现），退化为单项播放
            sources.getOrNull(startIndex)?.let {
                k.prepare(it)
                k.play()
                positionStore.saveMeta(it.uri, it.uri.substringAfterLast('/').ifBlank { it.uri })
                loadHistory()
            }
        }
    }

    /** 本地视频点选 → 所在文件夹整组作为队列（按当前排序），从点选项起播 */
    private fun onLocalVideoClick(v: LocalVideo) {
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

    // ---------- 本地视频库（V0.3：MediaStore 扫描；V0.5：文件夹分组 + 排序） ----------

    /** 排序模式循环顺序（点"排序"按钮循环切换） */
    private enum class SortMode(val labelRes: Int) {
        NAME(R.string.local_sort_name),
        SIZE(R.string.local_sort_size),
        DURATION(R.string.local_sort_duration),
    }

    private var sortMode = SortMode.NAME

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
            SortMode.NAME -> SortMode.SIZE
            SortMode.SIZE -> SortMode.DURATION
            SortMode.DURATION -> SortMode.NAME
        }
        binding.btnSortLocal.setText(sortMode.labelRes)
        loadLocalVideos()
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
        // R22：搜索过滤（内存过滤，MediaStore 全量扫描保留——千条级实测够用，分页取舍记 notes）
        val query = binding.etSearchLocal.text?.toString()?.trim().orEmpty()
        val list = mutableListOf<LocalVideo>()
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val selection = if (query.isEmpty()) null else "${android.provider.MediaStore.Video.Media.DISPLAY_NAME} LIKE ?"
        val selectionArgs = if (query.isEmpty()) null else arrayOf("%$query%")
        val projection = arrayOf(
            android.provider.MediaStore.Video.Media._ID,
            android.provider.MediaStore.Video.Media.DISPLAY_NAME,
            android.provider.MediaStore.Video.Media.DURATION,
            android.provider.MediaStore.Video.Media.SIZE,
            android.provider.MediaStore.Video.Media.BUCKET_DISPLAY_NAME, // 所在文件夹名（分组用）
        )
        contentResolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.DISPLAY_NAME)
            val durCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.SIZE)
            val bucketCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val contentUri = android.content.ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                list.add(
                    LocalVideo(
                        uri = contentUri.toString(),
                        name = cursor.getString(nameCol) ?: "",
                        durationMs = cursor.getLong(durCol),
                        sizeBytes = cursor.getLong(sizeCol),
                        folder = cursor.getString(bucketCol) ?: "其他",
                    )
                )
            }
        }
        // 分组：按文件夹聚合，文件夹间按名称排序；组内按当前排序模式排
        val grouped = list.groupBy { it.folder }
            .toSortedMap(compareBy { it })
            .map { (folder, videos) ->
                val sorted = when (sortMode) {
                    SortMode.NAME -> videos.sortedBy { it.name.lowercase() }
                    SortMode.SIZE -> videos.sortedByDescending { it.sizeBytes }
                    SortMode.DURATION -> videos.sortedByDescending { it.durationMs }
                }
                folder to sorted
            }
        (binding.localList.adapter as? VideoAdapter)?.submit(grouped)
        lastGrouped = grouped // R11：缓存分组结果，本地点选整组连播时定位用
    }

    data class LocalVideo(
        val uri: String,
        val name: String,
        val durationMs: Long = 0L,
        val sizeBytes: Long = 0L,
        val folder: String = "",
    )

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
        data class Video(val item: LocalVideo) : Row()
    }

    private class VideoAdapter(
        private val onClick: (LocalVideo) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val rows = mutableListOf<Row>()

        fun submit(grouped: List<Pair<String, List<LocalVideo>>>) {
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

        private fun formatMeta(v: LocalVideo): String {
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
        val k = kernel ?: return super.onKeyDown(keyCode, event)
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
        // 退出前落盘当前进度（07 专题二：onStop 节点保存 currentPosition）
        val k = kernel
        val mediaId = currentMediaId
        if (k != null && mediaId != null) {
            positionStore.save(mediaId, k.currentPositionMs, k.durationMs)
        }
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

    private fun releaseKernel() {
        kernel?.release()
        kernel = null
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
