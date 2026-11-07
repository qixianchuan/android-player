package com.atomcode.androidplayer

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.atomcode.androidplayer.data.LibraryRepository
import com.atomcode.androidplayer.databinding.ActivityMainBinding
import com.atomcode.androidplayer.kernel.KernelError
import com.atomcode.androidplayer.kernel.KernelMediaSource
import com.atomcode.androidplayer.kernel.KernelPlayer
import com.atomcode.androidplayer.kernel.KernelState
import com.atomcode.androidplayer.kernel.PlaylistSelectable
import com.atomcode.androidplayer.kernel.PlayerViewAttachable
import com.atomcode.androidplayer.playback.PlaybackPositionStore
import com.atomcode.androidplayer.render.EffectRenderView
import com.atomcode.androidplayer.session.PlaybackSession
import com.atomcode.androidplayer.util.StreamTypes
import com.atomcode.androidplayer.ui.CastSessionController
import com.atomcode.androidplayer.ui.FloatWindowController
import com.atomcode.androidplayer.ui.HistoryAdapter
import com.atomcode.androidplayer.ui.PipController
import com.atomcode.androidplayer.ui.PlayerDialogs
import com.atomcode.androidplayer.ui.VideoAdapter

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

    // 小窗悬浮播放（V0.5，R38：窗口创建/拖动/单击回前台/渲染转移全收口 FloatWindowController）
    private val floatController by lazy { FloatWindowController(this) }

    // 播放队列（R11）：UI 侧队列对话框仍读 session.currentPlaylist
    // R18 AB 循环 / R11 进度缓冲：状态由 session 持有，UI 读写经 session

    /** 最近一次本地列表分组结果（本地点选 → 整组队列的定位用） */
    private var lastGrouped: List<Pair<String, List<LibraryRepository.LocalVideo>>> = emptyList()

    // R14 进度缩略图：拖动抽帧器（R32a 起网络流也支持：本地走 MMR、网络走官方 FrameExtractor）
    private val frameFetcher by lazy { com.atomcode.androidplayer.preview.SeekFrameFetcher(this) }

    // R18 截图回调线程桥
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 下载列表查询的后台线程池（单线程，2026-10-13 R66）。
     *
     * 与 D-1（日志写盘移守护线程）、D-3（下载列表查询移后台）同族：主线程 I/O 一律移出。
     * D-3 用的是裸 `Thread {}.start()`——每点一次按钮建一个无界线程；本仓唯一有界的
     * 参考实现是 D-1 的单线程 executor。此处对齐：单线程保证查询顺序且池可回收，
     * daemon 线程不阻止进程退出，[onDestroy] 收尾（否则 Activity 重建会逐个泄漏线程）。
     */
    private val downloadExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "downloads-query").apply { isDaemon = true }
    }

    // R15 Cast 投屏（R38：会话监听/能力探测收口 CastSessionController）；castMode 下渲染在接收端
    private val castController by lazy {
        CastSessionController(this, object : CastSessionController.Host {
            override fun onCastSessionEstablished() = enterCast()
            override fun onCastSessionEnded() = exitCast()
        })
    }
    private var castMode = false

    // R38 画中画（参数计算收口 PipController）；onPictureInPictureModeChanged 留在 Activity
    private val pipController by lazy { PipController(this) }

    // R45 拆解四：10 个对话框/面板收口 ui/PlayerDialogs；本类只提供 Host 回调与起播入口
    // 2026-11-08 R67：改可空后备字段 + 访问器，不再用裸 `by lazy`。原因是 onDestroy 里的
    // `dialogs.release()` 若走懒初始化，会在**销毁时**才第一次构造这个对象（连同它的 Host
    // 匿名实现）——纯浪费，且在 Activity 已开始拆除时仍去碰 binding。有了后备字段，
    // 回收只针对"确实被创建过"的那一个，语义幂等（见 releaseDialogs()）。
    private var dialogsRef: PlayerDialogs? = null
    private val dialogs: PlayerDialogs
        get() = dialogsRef ?: PlayerDialogs(this, session, favoritesStore, object : PlayerDialogs.Host {
            override val effectView: EffectRenderView get() = binding.effectView
            override val playerView: PlayerView get() = binding.playerView
            override val effectEnabled: Boolean get() = this@MainActivity.effectEnabled
            override val castMode: Boolean get() = this@MainActivity.castMode
            override val floatMode: Boolean get() = floatController.floatMode
            override fun playUrl(url: String, mimeType: String?) =
                this@MainActivity.playUrl(url, mimeType)
            override fun enableEffect() = this@MainActivity.enableEffect()
            override fun disableEffect() = this@MainActivity.disableEffect()
            override fun showSubtitleStyleDialog() = this@MainActivity.showSubtitleStyleDialog()
        }).also { dialogsRef = it }

    /** 回收对话框层持有的后台线程（R67）；只对确实创建过的实例生效，可重复调用 */
    private fun releaseDialogs() {
        dialogsRef?.release()
        dialogsRef = null
    }

    /**
     * 应用持久化的字幕样式（R21）：Media3 延迟无官方 API（查证见 07 专题十四），样式可调。
     *
     * 留在 Activity 的原因：`PlayerView.subtitleView` 与 `CaptionStyleCompat` 在 media3 1.11
     * 仍是 @UnstableApi，搬进 `ui/PlayerDialogs` 会让 lint baseline 的存量条目失配、
     * 产生新的 UnsafeOptInUsageError（按 R41 约定不新增 baseline 条目）。
     */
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
    internal fun showSubtitleStyleDialog() {
        val prefs = getSharedPreferences("subtitle_style", MODE_PRIVATE)
        val colors = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFF00.toInt(), 0xFF66FFFF.toInt())
        val colorNames = arrayOf("白色", "黄色", "青色")
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val sizeLabel = android.widget.TextView(this).apply { textSize = 12f }
        fun refreshLabel(size: Float) {
            sizeLabel.text = getString(R.string.subtitle_size) + " ${size.toInt()}sp"
        }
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

    // R15 Cast 会话监听：R38 收口 CastSessionController（onStart/onStop 经 attach/detachListener 注册注销）

    private val subtitlePicker =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                session.subtitleUri = uri.toString()
                session.subtitleMimeType = resolveSubtitleMime(uri)
                android.widget.Toast.makeText(this, R.string.subtitle_selected, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

    /** 字幕 MIME 推断（R33 收口到 util/StreamTypes）：系统对 .srt 常返回 text/plain，按扩展名兜底；
     *  R57：未知扩展名返回 null（不设 SubtitleConfiguration 的 MIME，Media3 按内容探测） */
    private fun resolveSubtitleMime(uri: android.net.Uri): String? =
        StreamTypes.guessSubtitleMime(
            uri.lastPathSegment,
            contentResolver.getType(uri),
        )

    // ---------- 播放会话（R35）：UI 级回调经 sessionHost 接收，会话级逻辑在 PlaybackSession ----------

    private val sessionHost = object : PlaybackSession.Host {
        override fun onSessionStateChanged(state: KernelState) {
            binding.controllerView.onKernelStateChanged(state)
            if (state == KernelState.ENDED) {
                // ENDED 时历史清理（>95% 规则 + 兜底清）在 PlaybackSession.onStateChanged
                pipController.update(playing = false, floatMode = floatController.floatMode)
            } else {
                pipController.update(playing = state == KernelState.PLAYING, floatMode = floatController.floatMode)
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
        // R64：orientationLocked 的唯一读点（prefs 依赖 base context，构造期不可用，见属性处注释）
        orientationLocked = prefs.getBoolean("orientation_locked", false)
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
        binding.btnPlayHls.setOnClickListener { playUrl(SAMPLE_HLS, StreamTypes.MIME_HLS) }
        binding.btnPlayDash.setOnClickListener { playUrl(SAMPLE_DASH, StreamTypes.MIME_DASH) }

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
        ensureNotificationPermission()
    }

    /**
     * R45：Android 13（API 33）起通知是运行时权限——媒体通知（后台播放/通知栏控制/线控）
     * 与离线下载进度通知都依赖它。此前只在 Manifest 声明、从不申请，导致 13+ 上这些通知
     * 全部静默不显示（功能在，但用户看不到也点不到）。
     */
    private fun ensureNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
        }
    }

    // 方向锁（V0.2 收尾，SharedPreferences 持久化）
    private val prefs by lazy { getSharedPreferences("player_prefs", MODE_PRIVATE) }
    // R64 修复（P0，启动即崩）：原为 `private var orientationLocked = prefs.getBoolean(...)`，
    // 属性初始化器在**构造期**强制触发 prefs 的 lazy——而 Activity 实例化时 attachBaseContext
    // 尚未执行，base context 为 null → getSharedPreferences NPE → MainActivity 无法实例化。
    // 该行 2026-09-11（V0.2 收尾，507934fb）入库，编译/单测/走查都覆盖不到构造期，
    // R36 真机冒烟又一直推迟，故 63 轮未暴露（R64 首次上模拟器即崩，logcat 实证）。
    // 读点唯一化：只允许 onCreate 开头读一次，写入口仍只有 onToggleOrientationLock。
    private var orientationLocked = false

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
        // R63 E-11 **复核后改判**：原报告的判断错了，javap 打脸（见下方长注释）。
        //
        // 【事实】androidx.activity 1.8.0 的 `OpenDocument`：
        //   public class OpenDocument extends ActivityResultContract<String[], Uri>
        //   createIntent(): putExtra(EXTRA_MIME_TYPES, input); setType("*/*");
        // 两个要点：
        //  1. 入参**本来就是** `Array<String>`，不是"单个 type"。原来 `arrayOf(...)` 的写法是对的。
        //  2. `setType("*/*")` 是**无条件的**——不管数组里是什么，type 恒为 `*/*`，
        //     过滤完全由 EXTRA_MIME_TYPES 承担。所以"type 变通配导致选目录"这个担心不存在。
        //
        // 【原结论作废】R63 报告里"传数组会退化成逗号串 / 系统对未知 type 兜底放宽成 text/*"
        // 两句都是当时**没查框架源码**就写的推断，与字节码不符。
        //
        // 【E-11 剩下的真问题】只有一条且方向相反：原列表
        // (x-subrip / text/vtt / text/plain) **漏了 .ass/.ssa 的 MIME**。
        // 多数 ROM 把 .ass 报成 `text/x-ssa`（也有报 text/plain 的），漏报时选不中。
        // 注意 R57 有意让 resolveSubtitleMime 对 .ass/.ssa 返回 null（本项目只播 SRT/WebVTT），
        // 与"选不选得到"是两件事：列表要能选到，解析再按支持度拒绝。
        //
        // 【教训】"框架这么写会不会退化"必须 javap 看字节码，不能靠印象写进报告再照着改。
        subtitlePicker.launch(SUBTITLE_MIME_TYPES)
    }

    /** 流类型识别（R33 收口到 util/StreamTypes，纯逻辑可单测） */
    private fun guessMime(url: String): String? =
        StreamTypes.guessMime(url)

    // 视频比例切换（V0.5）：循环 resizeMode，Tip 实时反馈当前模式
    override fun onCycleResizeMode() {
        // R63 F-15：滤镜开启时不接受比例切换。EffectRenderView 是裸 GLSurfaceView，
        // computeFitScale() 硬编码 FIT（09 §三 的能力表已记载"滤镜管线只支持 FIT"），
        // 而滤镜态下 binding.playerView 是 GONE——原先这里改的是一个**不可见视图的属性**，
        // 随后还弹"已切换为填充"的 toast 误导用户。属于"宣称的功能路径不通"
        // （R45 方法论：看宣称的功能是否真的可达）。
        //
        // 用既有的 effectEnabled 单一真相源（本类 6 处其他判断都用它），而不是从
        // effectView 的可见性反推——那既重复状态，又会因 effectView 在某些路径下
        // 可见性与 effectEnabled 不同步而判错（首次实现就是这么写的，还招来一条 UseKtx 警告）。
        if (effectEnabled) {
            android.widget.Toast.makeText(this, R.string.ratio_fixed_by_effect, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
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
    override fun onShowSpeedPicker() = dialogs.showSpeedPicker()
    // 清晰度/音轨/字幕轨切换（06 草案 TrackSelectable 可选扩展接口）
    override fun onShowTracks() = dialogs.showTracks()
    // ---------- 滤镜（V0.5：镜像 + 亮度，GL 渲染管线 render/EffectRenderView） ----------
    // 滤镜面板 UI 收口 ui/PlayerDialogs；渲染路径切换仍属 Activity（要动 binding 与内核挂载）

    override fun onShowEffectPanel() = dialogs.showEffectPanel()

    /** 开启滤镜：画面改走 EffectRenderView（播放中实时切换渲染路径） */
    internal fun enableEffect() {
        effectEnabled = true
        val k = session.kernel ?: return
        binding.playerView.visibility = View.GONE
        binding.effectView.visibility = View.VISIBLE
        binding.effectView.onResume()
        binding.effectView.attachKernel { surface -> k.attachSurface(surface) }
    }

    /** 关闭滤镜：回到 PlayerView 常规渲染（内核重新挂 PlayerView 的 Surface） */
    internal fun disableEffect() {
        effectEnabled = false
        binding.effectView.deactivate()
        binding.effectView.onPause()
        binding.effectView.visibility = View.GONE
        binding.playerView.visibility = View.VISIBLE
        val k = session.kernel ?: return
        (k as? PlayerViewAttachable)?.attachPlayerView(binding.playerView)
    }

    // ---------- 小窗悬浮播放（V0.5，渲染转移方案） ----------

    override fun onShowFloatWindow() {
        if (floatController.floatMode) return
        if (!Settings.canDrawOverlays(this)) {
            android.widget.Toast.makeText(this, R.string.float_need_permission, android.widget.Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        if (castMode) {
            // CastKernel 渲染在接收端，无法转移本地悬浮窗（review 修复：此前会静默失败）
            android.widget.Toast.makeText(this, R.string.cast_connected, android.widget.Toast.LENGTH_SHORT).show()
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

    /** 渲染转移：窗口创建/内核挂载收口 FloatWindowController（R38）；主界面播放器区让位 */
    private fun enterFloat(k: KernelPlayer) {
        // 小窗与 PiP 自动进入互斥（都属"离开应用"的画中画形态）
        pipController.update(playing = k.isPlaying, floatMode = true)
        val attachable = k as? PlayerViewAttachable ?: return
        floatController.enter(attachable) { binding.playerView.visibility = View.GONE }
    }

    /** 返回主界面：移除悬浮窗，内核渲染转回主界面 PlayerView（review 修复：此前漏回接会黑屏） */
    private fun exitFloat() {
        // R63 B-5：此处原先传 `null`——而 floatController.exit 内部正是
        // `kernel?.attachPlayerView(null)`，传 null 等于把整段解绑调用短路，
        // 于是 PlayerViewAttachable 契约里"null = 解绑"这条**全项目从未被执行过**
        // （全仓唯一调用点就是这里，grep 确认），解绑分支是死代码。
        // 后果：小窗→主界面只是"再挂一个新的"，旧浮窗 SurfaceView 的监听仍挂着，
        // 其 surfaceDestroyed 晚到时会 attachSurface(null) 清掉新 Surface → 时序性黑屏。
        val attachable = session.kernel as? PlayerViewAttachable
        floatController.exit(attachable) // 先解绑悬浮窗渲染（内核不挂小窗了）
        binding.playerView.visibility = View.VISIBLE
        attachable?.attachPlayerView(binding.playerView)
        pipController.update(playing = session.kernel?.isPlaying == true, floatMode = false)
    }

    // ---------- 播放工具面板（R18：AB 循环 / 逐帧 / 截图） ----------

    override fun onShowToolsDialog() = dialogs.showToolsDialog()
    /** 逐帧步进：按 25fps 近似（40ms），步进前自动暂停 */
    /**
     * 截图：PixelCopy（API 26+）从窗口复制播放区域——SurfaceView/GLSurfaceView
     * （滤镜模式）通吃，字幕 overlay 一并截到；保存走 MediaStore（Android 10+ 免权限）。
     */
    // ---------- 内容生态（V0.8：R20 收藏 / R21 字幕样式 / R22 搜索） ----------

    /** 收藏管理：收藏/取消当前 + 已收藏列表点选二级操作 */
    /** 应用持久化的字幕样式（R21）：Media3 延迟无官方 API（查证见 07 专题十四），样式可调 */
    /** 字幕样式面板（R21）：大小滑杆 + 颜色三选 + 背景开关，实时应用并持久化 */
    /** 收藏/字幕样式入口并入工具面板（R20/R21） */

    /** 均衡器（R19）：Equalizer 挂应用级 audioSessionId，逐频段 SeekBar */
    // ---------- 画中画 PiP（V0.4，R38：参数计算收口 PipController；回调 onPictureInPictureModeChanged 是本方法，留在 Activity） ----------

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

    /** 渲染挂载（playUrl / playPlaylist 共用）：滤镜模式走 EffectRenderView，常规挂 PlayerView（R38 经 PlayerViewAttachable 统一） */
    private fun attachRender(k: KernelPlayer) {
        if (effectEnabled) {
            binding.playerView.visibility = View.GONE
            binding.effectView.visibility = View.VISIBLE
            binding.effectView.onResume()
            binding.effectView.attachKernel { surface -> k.attachSurface(surface) }
        } else {
            (k as? PlayerViewAttachable)?.attachPlayerView(binding.playerView)
        }
    }

    // ---------- 播放队列（R11，服务 V0.6 连播） ----------

    override fun onShowPlaylist() = dialogs.showPlaylist()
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
        val ctx = castController.castContext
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
        if (castMode) {
            // R63 E-02：卡死态自愈。此前是裸 `if (castMode) return` —— 当 castMode 为 true
            // 但会话早已在后台死掉时（见 onStart 的对账），用户重新选设备本应重建投屏，
            // 却被这一行直接 return 掉：播放器区全黑、播放/暂停/进度全打到死会话，
            // **只能杀进程**。这里在卡死态先自愈再继续。
            if (!castController.hasActiveSession()) exitCast() else return
        }
        val uri = session.currentMediaId
        if (uri == null || !uri.startsWith("http")) {
            // 接收端拿不到手机本地 content:// 文件
            android.widget.Toast.makeText(this, R.string.cast_local_only, android.widget.Toast.LENGTH_LONG).show()
            castController.castContext?.sessionManager?.endCurrentSession(true)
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

    // 同 showDownloadActions：整段是 media3 离线下载 API（全 @UnstableApi），调用点整体豁免
    @SuppressLint("UnsafeOptInUsageError")
    override fun onDownloadCurrent() {
        val id = session.currentMediaId
        if (id == null) {
            android.widget.Toast.makeText(this, R.string.download_none, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        // R51：已存在的任务里，**失败态**要允许从这里重试（否则用户点"下载"只得到
        // "已在下载列表"，却没有任何前进的路）；进行中/已完成的仍按原逻辑提示已存在。
        val existing = com.atomcode.androidplayer.offline.OfflineStore.download(this, id)
        val retryingFailed = existing != null &&
            existing.state == androidx.media3.exoplayer.offline.Download.STATE_FAILED
        if (existing != null && !retryingFailed) {
            android.widget.Toast.makeText(this, R.string.download_exists, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val title = id.substringAfterLast('/').ifBlank { id }
        // 重试直接复用原 request（保留缓存分片）；新建则按当前标题构造
        val request = existing?.request
            ?: com.atomcode.androidplayer.offline.OfflineStore.buildRequest(id, title)
        // R62：foreground=true——用户显式发起的下载应当立刻以前台服务驱动
        // （官方 DemoDownloadService 同款）；旧实现传 false，退后台/划任务后服务随时被停，
        // 配合 getScheduler() 补齐前，未完成任务只能用户重进 App 手动重试
        androidx.media3.exoplayer.offline.DownloadService.sendAddDownload(
            this,
            com.atomcode.androidplayer.offline.PlayerDownloadService::class.java,
            request,
            /* foreground = */ true,
        )
        // 重试同样是"重新入队"，沿用同一条提示（不会误导成"已在列表"）
        android.widget.Toast.makeText(this, R.string.download_added, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 下载管理：全量任务快照 → 点选弹出对应操作（状态相关：暂停/恢复/播放/删除） */
    private fun showDownloadsDialog() {
        // 2026-10-13 走查 D-3（R63 F-17 挂账销项）：OfflineStore.downloads() 是
        // **同步磁盘 I/O**（DefaultDownloadIndex → FrameworkSQLiteOpenHelper），
        // 原实现直接在按钮点击（主线程）里跑——任务多时对话框弹出前主线程 jank。
        // 移后台线程查询，回来后构建对话框；Activity 已销毁则丢弃（isDestroyed 守卫）。
        // store 内部自行转 applicationContext，传入它不会泄漏 Activity。
        val loading = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.downloads_manage)
            .setMessage(R.string.downloads_loading)
            .setCancelable(true)
            .show()
        runCatching {
            downloadExecutor.execute {
                val list = com.atomcode.androidplayer.offline.OfflineStore.downloads(this)
                mainHandler.post {
                    if (isDestroyed) return@post
                    loading.dismiss()
                    if (list.isEmpty()) {
                        android.widget.Toast.makeText(
                            this, R.string.download_none, android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        return@post
                    }
                    showDownloadsListDialog(list)
                }
            }
        } // runCatching：onDestroy 已 shutdown 时 submit 会抛 RejectedExecutionException
    }

    /** 下载列表对话框本体（查询结果回来后构建，见 showDownloadsDialog） */
    @SuppressLint("UnsafeOptInUsageError")
    private fun showDownloadsListDialog(
        list: List<androidx.media3.exoplayer.offline.Download>,
    ) {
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

    // 本函数通篇在驱动 media3 的离线下载 API（DownloadService / Download.* 全为 @UnstableApi），
    // 按 R51 约定在调用点整体豁免，不再往 lint-baseline 追加条目（见 notes/r51-code-review.md）
    @SuppressLint("UnsafeOptInUsageError")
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

                // R51：失败任务此前只能删除、无法重试（用户得删掉再加一遍）。
                // 注意**不能**用 sendResumeDownloads：失败是终态，AndroidX 的
                // DownloadManager.syncTasks() 根本不会遍历到它（终态不在 downloads 列表里，
                // 遇到 STATE_FAILED 直接抛 IllegalStateException），点了不会有任何反应。
                // 正确做法是重新 addDownload 同一 request —— mergeRequest() 对终态任务
                // 按"新建下载"处理并置回 QUEUED；已下载的分片仍在 Cache 里，不会从头再来。
                androidx.media3.exoplayer.offline.Download.STATE_FAILED ->
                    add(R.string.download_action_retry to "retry")

                // 正在删除：无额外操作，仅保留下面的"删除"（显式列出以覆盖 SwitchIntDef 警告）
                androidx.media3.exoplayer.offline.Download.STATE_REMOVING -> Unit
            }
            add(R.string.download_action_delete to "delete")
        }
        val labels = actions.map { getString(it.first) }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(com.atomcode.androidplayer.offline.OfflineStore.titleOf(download))
            // R63 E-09：显式声明 pause/resume 是**全局**指令。
            // media3 的 sendPauseDownloads/sendResumeDownloads 作用���全部任务
            // （逐任务控制要改用 DownloadManager 直接改状态），而这个对话框是**按单个任务**弹的，
            // 用户在"42% movie.mp4"的菜单里点"全部暂停"，看不出会影响其他正在下载的任务。
            // 文案本身已写"全部"，但入口按单任务呈现 → 行为与呈现不符。
            .setMessage(
                if (actions.any { it.second == "pause" || it.second == "resume" })
                    getString(R.string.download_actions_global_hint)
                else null
            )
            .setItems(labels) { dialog, which ->
                when (actions[which].second) {
                    "pause" -> androidx.media3.exoplayer.offline.DownloadService.sendPauseDownloads(
                        this, com.atomcode.androidplayer.offline.PlayerDownloadService::class.java, false,
                    )

                    // R62：resume 后用户期望"正在下"，前台驱动（同 addDownload）
                    "resume" -> androidx.media3.exoplayer.offline.DownloadService.sendResumeDownloads(
                        this, com.atomcode.androidplayer.offline.PlayerDownloadService::class.java, true,
                    )

                    "play" -> playUrl(id)

                    // 重试 = 重新入队同一 request（见 actions 里的说明：失败态不能用 resume）
                    "retry" -> androidx.media3.exoplayer.offline.DownloadService.sendAddDownload(
                        this,
                        com.atomcode.androidplayer.offline.PlayerDownloadService::class.java,
                        download.request,
                        /* foreground = */ true, // R62：同 addDownload
                    )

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

    /**
     * R22 搜索防抖（2026-10-13 走查 U-4）：300ms。
     *
     * 原实现 afterTextChanged 每字符触发一次 loadLocalVideos——
     * ContentResolver 查询 + cursor 全量遍历 + 分组排序全在主线程，
     * 大媒体库（数千条）连续输入时可见卡顿。防抖后连续输入只扫一次。
     */
    private val searchDebounce = android.os.Handler(android.os.Looper.getMainLooper())
    private val searchRunnable = Runnable { loadLocalVideos() }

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
        binding.btnFavorites.setOnClickListener { dialogs.showFavoritesDialog() }
        // R21：应用持久化的字幕样式
        applySubtitleStyle()
        // R22 本地库搜索（2026-10-13 走查 U-4：加 300ms 防抖，见 searchDebounce）
        binding.etSearchLocal.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                searchDebounce.removeCallbacks(searchRunnable)
                searchDebounce.postDelayed(searchRunnable, SEARCH_DEBOUNCE_MS)
            }
        })
    }

    /** 已用缓存大小（SimpleCache.cacheSize 增量记账，O(1)） */
    private fun updateCacheInfo() {
        val mb = com.atomcode.androidplayer.playback.PlaybackCache.currentSizeBytes() / (1024.0 * 1024.0)
        binding.cacheInfo.text = getString(R.string.cache_size, mb)
    }

    private fun loadHistory() {
        // R63 E-07：借本函数顺带刷新缓存占用。原先 updateCacheInfo() 只在
        // setupLocalVideos()（onCreate）与"清空缓存"后被调，而 onCreate 时
        // PlaybackCache.cache 还是 null（首次播放才创建）→ 初始恒显示 0MB，
        // 且之后无论播了多少都再不刷新，用户看到的是**一个永久不变的数字**。
        // currentSizeBytes() 是 O(1) 的 cacheSpace 增量记账（V0.5 设计），随时读都便宜。
        updateCacheInfo()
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

    /**
     * 本地视频读取权限（R45 修复）：此前固定申请 `READ_MEDIA_VIDEO`，而它是 API 33 才引入的——
     * 在 API 24~32 上是未知权限，`requestPermissions` 会**静默拒绝**（不弹框），
     * 于是低版本设备上本地视频库永远拉不到内容。改为按版本选择权限名。
     */
    private fun readVideoPermission(): String =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.Manifest.permission.READ_MEDIA_VIDEO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasReadPermission(): Boolean {
        if (checkSelfPermission(readVideoPermission()) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        // Android 14（API 34）起用户可"仅选中部分媒体"：授予的是
        // READ_MEDIA_VISUAL_USER_SELECTED，MediaStore 只返回已选中的条目——
        // 这同样算有权限，不应反复弹权限框
        return android.os.Build.VERSION.SDK_INT >= 34 &&
            checkSelfPermission(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun requestReadPermission() {
        requestPermissions(arrayOf(readVideoPermission()), REQ_PERMISSION)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSION) {
            // R63 E-12：改用 hasReadPermission() 判定，不再只看 grantResults.firstOrNull()。
            // Android 14（API 34）用户在授权弹窗里选"**仅部分照片**"时，系统回调的
            // grantResults 是 **DENIED**，但同时授予了 READ_MEDIA_VISUAL_USER_SELECTED
            // （见上方 hasReadPermission 的第二个分支）。原实现只看 DENIED/GRANTED，
            // 于是**不刷新列表**——用户明明已授权，界面却像没给权限，得再点一次"刷新"，
            // 属于 R45「功能在、路径不通」那一类。
            if (hasReadPermission()) loadLocalVideos()
        }
        // REQ_NOTIFICATION：拒绝只是没有通知（播放/下载本身不受影响），无需额外处理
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
    /** 列表行：文件夹头 或 视频（分组浏览模型） */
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
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                // 2026-10-13 走查 U-3：补 duration 上界钳制（与双击快进的 coerceAtMost 对齐）。
                // Media3 内部会钳无实际危害，但 ijk 的 seekTo 超尾会走 onCompletion——
                // 连播队列里按媒体键快进可能直接切到下一集，与双击快进行为分叉。
                // 直播态（duration<=0）不钳：ijk 侧天然无效 seek。
                val dur = k.durationMs
                val target = k.currentPositionMs + 10_000L
                k.seekTo(if (dur > 0) target.coerceAtMost(dur) else target)
            }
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
        // R62：小窗/Cast 存活期间 onStop 早退跳过了落盘，而划掉任务只走 onDestroy——
        // 全程无人 saveProgressNow，断点回退到开小窗之前。在释放内核前补一次落盘
        //（正常路径 kernel 已在 onStop 释放为 null，save 内部短路，无副作用）
        session.saveProgressNow()
        // 小窗存活期间 Activity 被销毁（如用户划掉任务）：移除悬浮窗，
        // Media3 播放交 Service 继续（音频+通知）；ijk 无 Service 随之停止
        floatController.destroy()
        // 2026-10-13 走查 U-4：撤掉未执行的防抖扫描，避免销毁后仍触发一次全量 MediaStore 查询
        searchDebounce.removeCallbacks(searchRunnable)
        // R66：回收下载查询线程池（不 shutdownNow——中断在跑的 SQLite 查询比留下
        // 队列内残余任务更糟；残余任务回主线程后由 isDestroyed 守卫丢弃）
        downloadExecutor.shutdown()
        // R67：崩溃日志读盘线程同款回收（PlayerDialogs 里的 crashIoExecutor）
        releaseDialogs()
        // 兜底释放（正常路径 onStop 已释放，幂等）
        // 2026-11-08 R67：改走 session.release() 而不是 releaseKernel()。
        // PlaybackSession.release() 的 KDoc 是"全量释放（onDestroy 兜底，幂等）"=
        // releaseKernel() + progressBuffer.clear()，但**全仓无任何调用方**——Activity 这里
        // 调的是只做前一半的 releaseKernel()，于是 progressBuffer 里的旧项进度条目
        // 一直留到进程结束（R63 C-4 收紧了它的语义："落盘成功后即 remove，否则陈旧条目
        // 会把早已看完的媒体'复活'成有断点"，缓冲只增不减正是那条要防的状态）。
        // release() 幂等，且内部第一件事就是 releaseKernel()，行为等价 + 补上收尾。
        session.release()
    }

    override fun onStop() {
        super.onStop()
        // 官方模式：Cast 会话监听随 onStart/onStop 注册注销（R38 收口 castController）
        castController.detachListener()
        // 小窗/Cast 模式：渲染已被外部接管，不断开（否则小窗黑屏/投屏断流）
        if (floatController.floatMode || castMode) return
        // 退出前落盘当前进度（07 专题二：onStop 节点保存 currentPosition；R35 收口 session.saveProgressNow）
        session.saveProgressNow()
        // 释放 Controller 但不销毁 Service：播放转入后台继续（07 专题一），
        // 返回 App 后重新点选即从断点恢复
        releaseKernel()
    }

    override fun onStart() {
        super.onStart()
        // R15：Cast 会话监听（官方 onStart 注册 / onStop 注销模式，R38 收口 castController）
        castController.attachListener()
        // R63 E-02：Cast 会话状态**主动对账**。
        // 官方 SessionManager 不会为"已结束的会话"补发回调，而 onStop 已经
        // detachListener() 了 —— 期间会话结束就永远收不到 onSessionEnded。
        // 结果：回前台时 castMode 仍为 true、playerView 仍 GONE、内核仍是对着
        // 已死会话的 CastKernel，而 enterCast 的早退又堵死了自愈 → 黑屏且只能杀进程。
        // 这里在 attach 之后立刻查一次 currentCastSession 对账。
        if (castMode && !castController.hasActiveSession()) exitCast()
        // R56：后台返回重连——onStop 释放过内核时按断点重建，消除 Home 返回黑屏/控制失效
        //（小窗/Cast 模式内核未释放，session 内幂等短路）
        session.resumeIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        // 滤镜 GL 渲染线程随 Activity 前后台启停
        if (effectEnabled) binding.effectView.onResume()
        // 从小窗返回应用：回归主界面渲染
        if (floatController.floatMode) exitFloat()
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
        /** 搜索防抖窗口（ms，2026-10-13 走查 U-4）：短于"用户以为卡死"的阈值，又足够合并连续击键 */
        private const val SEARCH_DEBOUNCE_MS = 300L

        // docs/learning/05 §A 公开测试流
        private const val SAMPLE_MP4 =
            "https://storage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
        private const val SAMPLE_HLS = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
        private const val SAMPLE_DASH =
            "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd"

        // 2026-11-08 R67：HLS/DASH 的 MIME **不再在本类重复定义**——`util/StreamTypes`
        // 早已是这两条字面量的唯一来源（guessMime 就是按它返回），此处再写一份等于
        // 同一事实两处维护：改一处另一处静默漂移，且样例流按钮传的值与自动识别结果
        // 可能不再是同一个字符串。直接用 StreamTypes 的常量。

        // R63 E-11：字幕选择器的 type 过滤。用 text/* 兜住各 ROM 对 .srt 的不同 MIME 归类
        // （部分 ROM 认 application/x-subrip，部分认 text/plain），并把 .ass/.ssa 一并纳入
        // —— 由 resolveSubtitleMime 决定是否接受（它对 .ass/.ssa 返回 null，属有意为之）。
        // 注：这里刻意用行注释而不是 KDoc —— 注释正文里含 "text/*" 字面量，
        // 放进块注释时极易与相邻的 "*/" 组合出提前终止（本轮就踩过一次）。
        /**
         * 外挂字幕在系统文件选择器里要能选到的 MIME 列表（R63 E-11 复核后收口）。
         *
         * 注意这跟"本项目能不能播"是两件事：这里只管**让选得中**，
         * 选回来之后仍由 `resolveSubtitleMime` 按 R57 的决定拒绝 .ass/.ssa（只播 SRT/WebVTT）。
         *
         * - `application/x-subrip` —— .srt 的事实标准（未在 IANA 注册，但各家都这么报）
         * - `text/x-ssa` —— .ass/.ssa 的通行 MIME，**R63 补上**（原列表漏了它）
         * - `text/vtt` —— WebVTT
         * - `text/plain` —— 部分 ROM 把 .srt/.ass 当纯文本报
         *
         * 2026-11-08 R67：本块此前整体贴在 0 列（companion 内其余成员缩进 8 格），是 R63
         * E-11 那次编辑留下的排版破损——已对齐。功能无变化。
         */
        private val SUBTITLE_MIME_TYPES = arrayOf(
            "application/x-subrip",
            "text/x-ssa",
            "text/vtt",
            "text/plain",
        )

        private const val REQ_PERMISSION = 1001
        private const val REQ_NOTIFICATION = 1002
    }
}
