package com.atomcode.androidplayer.kernel

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.media3.ui.PlayerView
import tv.danmaku.ijk.media.player.IMediaPlayer
import tv.danmaku.ijk.media.player.IjkMediaPlayer

/**
 * ijkplayer 第二内核（V0.5，验证 06 草案的抽象）：
 * - 语义适配：ijk 无 playWhenReady，用 pendingPlayWhenReady 标志模拟 Media3 模型（06 草案 §二）
 * - 状态映射：ijk 只有 onInfo/onError/onCompletion 离散回调，手动维护 KernelState 状态机
 * - 渲染分离：attachPlayerView 从 PlayerView 取出 SurfaceView/TextureView 的 Surface
 * - 速度：setSpeed 走 native（配 soundtouch 选项变速不变调）；音量双声道 ijk 不支持，no-op
 * - 外挂字幕/清晰度切换：ijk 弱支持，不实现 TrackSelectable（06 草案 §四"差异不进核心"的验证）
 */
class IjkPlayerKernel(context: Context) : KernelPlayer, SpeedSelectable, PlaylistSelectable, PlayerViewAttachable {

    companion object {
        init {
            // native 库只需加载一次（官方示例在 Application；收口在内核类更内聚）
            IjkMediaPlayer.loadLibrariesOnce(null)
        }

        private const val POLL_INTERVAL_MS = 500L
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var player: IjkMediaPlayer? = null
    private var listener: KernelListener? = null
    private var pendingSurface: Surface? = null

    // playWhenReady 语义适配（06 草案 §二）：prepared 后据此决定是否 start
    private var pendingPlayWhenReady = false

    // 播放队列（R11）：ijk 无 timeline 概念，内部模拟（切换 = 释放旧实例 + prepare 新实例）
    private val playlist = mutableListOf<KernelMediaSource>()
    private var playlistIndex = -1

    // R40 重连用：当前源快照（单项 prepare 路径 playlist 为空，不能依赖队列取回）
    private var currentSource: KernelMediaSource? = null

    // ijk 无缓冲百分比查询接口，用 onInfo 事件粗略维护
    @Volatile
    private var bufferedPercent = 0

    // R40 直播重连：当前重连尝试数（prepared 成功归零；换源归零——R51 才真正补上，见 doPrepare）
    private var reconnectAttempt = 0

    // R62：跨 prepared 不归零的重连总预算——修"能握手即断流"的坏直播退化为无限 1s 重连
    // （见 ReconnectPolicy.effectiveAttempt 注释）；换源/释放归零
    private var reconnectBudget = 0

    // R47 显式直播标志（源级）：prepared 后确认无时长才置 true；重连路径保留，
    // 新源 prepare 重置——修 r45 遗留 §2"点播 prepared 前出错被误判直播静默重连"
    private var liveConfirmed = false

    // R50：是否曾 prepared 成功——prepared 前时长恒未知，不允许据此判直播（R47 核心语义）
    private var preparedOnce = false

    // R63 B-8：释放幂等标志，与 Media3ControllerKernel 对齐（release 二次调用直接早退）
    private var released = false

    private var state: KernelState = KernelState.IDLE
        set(value) {
            // 2026-11-08 R67：补同状态去重，与 Media3ControllerKernel.setState 及
            // CastKernel.dispatchState 对齐（三家此前只有 media3 判重）。
            // 为什么对 ijk 也安全：本类的赋值点已把"从 A 到 A"的伪迁移挡掉大半，
            // 但 onInfo 的 MEDIA_INFO_BUFFERING_START/END 与 onPrepared / play() 之间存在
            // 重复置同一状态的路径（如 BUFFERING_END 置 READY 后又 onPrepared 置 READY），
            // 每次都会向会话层与 UI 派发一次。消费方幂等，重复无信息量。
            // 判据收口 StateDispatchPolicy（纯函数，已入测试网）。
            if (!StateDispatchPolicy.shouldDispatch(field, value)) return
            field = value
            listener?.onStateChanged(value)
        }

    // —— KernelPlayer：生命周期 ——

    override fun prepare(source: KernelMediaSource) {
        // R62：单项路径也满足 PlaylistSelectable 契约——playlist 维护收口在 doPrepare
        mainHandler.post { doPrepare(source) }
    }

    // —— PlaylistSelectable（R11）：内部队列模拟 ——

    override fun setPlaylist(items: List<KernelMediaSource>, startIndex: Int) {
        mainHandler.post {
            // R45：空队列直接返回——旧实现 startIndex.coerceIn(0, -1) 会抛 IllegalArgumentException
            if (items.isEmpty()) return@post
            playlist.clear()
            playlist.addAll(items)
            playlistIndex = startIndex.coerceIn(0, items.size - 1)
            // R63 B-1：补起播意图。PlaylistSelectable.setPlaylist 的 KDoc 契约是
            // "建立播放队列并**从 startIndex 起播**"，Media3 侧 doSetPlaylist 无条件 c.play()。
            // ijk 侧走 pendingPlayWhenReady（默认 false），而 PlaybackSession.playPlaylist
            // 只在**无** PlaylistSelectable 的兜底分支里才调 play() → ijk 构建上
            // 点选本地视频永远停在首帧，播放键显示"播放"，必须手动点一次才起播。
            // 置位必须早于 doPrepare：onPrepared 读的就是这个标志。
            pendingPlayWhenReady = true
            doPrepare(playlist[playlistIndex])
            // R63 C-7：派发切项。next/previous/selectIndex/连播 四处都派发，唯独入口没有 →
            // PlaybackSession 依赖 onMediaItemChanged 做 recordHistory（首项历史）与
            // AB 跨项重置，ijk 下都不执行。dispatch 放 doPrepare 之后，让内核事实先建立。
            listener?.onMediaItemChanged(playlistIndex)
        }
    }

    override fun next(): Boolean {
        val n = playlistIndex + 1
        if (playlistIndex < 0 || n >= playlist.size) return false
        playlistIndex = n
        mainHandler.post { doPrepare(playlist[n]) }
        // 2026-10-13 走查 K-2：派发统一收口 mainHandler（与 setPlaylist 内派发同线程）。
        // 原实现直接在调用线程派发——当前唯一调用方 PlaybackSession 均主线程调用，
        // 无现实风险，但 PlaylistSelectable 的线程契约不应留两处口径。
        // post 顺序保证 doPrepare（内核事实先建立）之后再派发，与 setPlaylist 一致。
        mainHandler.post { listener?.onMediaItemChanged(n) }
        return true
    }

    override fun previous(): Boolean {
        val pIdx = playlistIndex - 1
        if (playlistIndex < 0 || pIdx < 0) return false
        playlistIndex = pIdx
        mainHandler.post { doPrepare(playlist[pIdx]) }
        mainHandler.post { listener?.onMediaItemChanged(pIdx) } // K-2：同上，统一主线程派发
        return true
    }

    override val currentIndex: Int
        get() = playlistIndex

    override val itemCount: Int
        get() = playlist.size

    override fun selectIndex(index: Int) {
        if (index !in playlist.indices) return
        playlistIndex = index
        mainHandler.post { doPrepare(playlist[index]) }
        mainHandler.post { listener?.onMediaItemChanged(index) } // K-2：同上，统一主线程派发
    }

    private fun doPrepare(source: KernelMediaSource, keepLiveFlag: Boolean = false) {
        // 换源前先释放旧实例（ijk 实例不可复用，官方推荐 reset/release 换新）。
        // R49 review 修正：这两行在 R47 加 keepLiveFlag 参数时被误删——后果是换源/列表切集/
        // 连播/重连每次都新建 IjkMediaPlayer 而旧实例永不 release（native 解码器与内存逐次泄漏）。
        releasePlayer()
        currentSource = source // R40：重连快照（单项路径 playlist 为空时回退用）
        if (!keepLiveFlag) {
            liveConfirmed = false // R47：新源重置；重连路径保留直播确认
            preparedOnce = false // R50：新源未 prepared，时长重新回到"未知"
            // R51 修正：字段注释一直写"换源/释放清零"，但代码只在 onPrepared 归零——
            // 后果是"直播 A 退避到第 2 次后换到直播 B"，B 的首个网络错误直接按第 2 次退避（4s 而非 1s）。
            // 这里补上换源复位；重连路径（keepLiveFlag=true）必须保留计数，否则退避永不推进。
            reconnectAttempt = 0
            reconnectBudget = 0 // R62：换源重置总预算（重连路径 keepLiveFlag=true 保留两个计数）
        }
        // R62：prepare 直调路径（非队列）把当前项固化为单项队列，契约"单项播放为 1"；
        // 结构相等则保留原队列（重连/连播切项不炸掉整队）
        val collapsedToSingle = playlist.getOrNull(playlistIndex) != source
        if (collapsedToSingle) {
            playlist.clear()
            playlist.add(source)
            playlistIndex = 0
            // R63 B-2：塌成单项队列时**派发切项**。R62 A7 只补了计数侧（itemCount=1），
            // 事件侧仍缺 → PlaybackSession.currentMediaId 只在 onMediaItemChanged 里被赋值，
            // ijk 下恒为 null：断点落盘（saveProgressNow 早退）、R56 后台恢复
            // （resumeIfNeeded 早退）、下载当前项、进度缓冲全部失效。
            //
            // 放在这里而不是 prepare() 外层，是为了让"是否切项"只有一个判据
            // （是否塌成单项），且天然不重复派发：
            //   · setPlaylist / next / previous / selectIndex / 连播 都已让
            //     playlist.getOrNull(playlistIndex) == source 成立 → 不进本分支，各自派发
            //   · scheduleReconnect 走 keepLiveFlag=true 的重连，同项 → 不进本分支，
            //     所以重连不会产生伪切项事件
            listener?.onMediaItemChanged(playlistIndex)
        }
        state = KernelState.PREPARING
        bufferedPercent = 0

        val p = IjkMediaPlayer()
        player = p
        try {
            p.setDataSource(appContext, Uri.parse(source.uri))
        } catch (e: Exception) {
            // 2026-10-13 走查 K-1：失败即释放。原实现早退时把已创建的实例继续挂在
            // player 字段上（直到下一次 doPrepare/release 才 releasePlayer），期间
            // isPlaying/currentPositionMs/durationMs 等查询都打在这个"没有数据源"的
            // 实例上（有 try/catch 兜底不崩，但语义上是拿坏实例应答查询）。
            releasePlayer()
            emitError(KernelError.Category.UNSUPPORTED, null, e.message)
            state = KernelState.IDLE
            return
        }

        // 播放器选项（对照 03 源码阅读 GSY/dkplayer 的 ijk 配置实测）
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "start-on-prepared", 0) // 关闭自动起播，由 pendingPlayWhenReady 决定
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 1)        // 硬解
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1)
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "soundtouch", 1)        // 变速不变调
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "fast-open", 1)

        p.setOnInfoListener { _, what, extra ->
            onInfo(what, extra)
            true // OnInfoListener 契约要求返回 Boolean（true = 已处理）
        }
        p.setOnErrorListener { _, what, extra ->
            val category = mapErrorCategory(what)
            // R40 直播自愈 + R47/R50 显式门卫：仅"确认直播"的流在网络错误时退避重连；
            // 点播与时长未知态一律上抛 UI（修复点播起播失败被静默重试）。
            // R50：此处用实时时长**重算**判定——moov 后置的 MP4 在 prepared 时可能读不到时长，
            // 错误发生时若已就绪即自动纠正为"非直播"，不再静默重连。
            liveConfirmed = ReconnectPolicy.isLiveStream(preparedOnce, currentDurationMsOrUnknown())
            val reconnectDelay = if (category == KernelError.Category.NETWORK) {
                // R62：有效计数经 effectiveAttempt 抬升——连续失败走 reconnectAttempt，
                // "prepared 成功又断流"的循环走不归零的 reconnectBudget
                ReconnectPolicy.nextDelay(
                    ReconnectPolicy.effectiveAttempt(reconnectAttempt, reconnectBudget),
                    liveConfirmed,
                )
            } else {
                null
            }
            if (reconnectDelay != null) {
                reconnectAttempt += 1
                reconnectBudget += 1
                scheduleReconnect(reconnectDelay)
            } else {
                // R63 B-3：放弃重连是**可达终态**（R62 A5 的 effectiveAttempt 让
                // "能握手即断流"的坏直播从无限 1s 重连变成有限次后退放弃），
                // 而本分支原先只 emitError、状态原地不动 —— 而 scheduleReconnect
                // 已经把 state 置成 BUFFERING，于是永久停在"缓冲中"，
                // 且 play() 的门卫只收 ENDED/READY/PAUSED → **播放键点了没反应**。
                //
                // 对齐 Media3：ExoPlayer 出错后 playbackState 转 STATE_IDLE，
                // 控制器据此恢复"播放"图标并允许重新起播（换源/重选即可恢复）。
                // stopPolling 同理：退避窗口内继续 500ms 轮询一个已死实例毫无意义。
                stopPolling()
                state = KernelState.IDLE
                emitError(category, what, "ijk error what=$what extra=$extra")
            }
            true
        }
        p.setOnCompletionListener {
            // 注：ijk 的 EventHandler 绑构造线程 Looper，回调实际在主线程（R62 纠正旧注释）；
            // post 仅为与 doPrepare 同一执行域、防将来改构造线程
            mainHandler.post {
                if (playlistIndex >= 0 && playlistIndex + 1 < playlist.size) {
                    // 列表自动连播：不经 ENDED 直接切下一项
                    playlistIndex += 1
                    listener?.onMediaItemChanged(playlistIndex)
                    doPrepare(playlist[playlistIndex])
                } else {
                    state = KernelState.ENDED
                    stopPolling()
                }
            }
        }
        p.setOnVideoSizeChangedListener { _, width, height, _, _ ->
            listener?.onVideoSizeChanged(width, height, 0)
        }
        p.setOnPreparedListener {
            state = KernelState.READY
            reconnectAttempt = 0 // R40：起播成功，重连计数归零
            // R47/R50 显式直播判定：prepared 后读实时时长——>0 确认点播、<=0 确认直播
            preparedOnce = true
            liveConfirmed = ReconnectPolicy.isLiveStream(preparedOnce, currentDurationMsOrUnknown())
            val start = source.startPositionMs
            if (start > 0L) p.seekTo(start)
            if (pendingPlayWhenReady) {
                p.start()
                state = KernelState.PLAYING
            }
            // R54：换源/重连后新实例不继承速度——ijk setSpeed 不跨实例，记忆值须重投
            if (lastSpeed != 1.0f) {
                try {
                    p.setSpeed(lastSpeed)
                } catch (_: IllegalStateException) {
                }
            }
            // R63 B-11：循环同理——ijk 的 "loop" 是 prepare 期读取的 option，运行期 setOption
            // 不生效，且原实现既不记忆也不重投（对照上面 lastSpeed 的 R54 处理），是纯 no-op。
            // 按 lastSpeed 同款模式记忆 + onPrepared 重投，让三内核的 setLooping 契约真正对齐。
            if (lastLoop) {
                try {
                    p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "loop", 1)
                } catch (_: IllegalStateException) {
                }
            }
            startPolling()
        }

        pendingSurface?.let { p.setSurface(it) }
        // R54：不再无条件置 true——PREPARING 期用户 pause() 已置 false，
        // 这里覆写会吞掉该暂停（起播语义由 play() 置位，UI 层 prepare 后总是跟 play()）
        p.prepareAsync()
    }

    override fun release() {
        // R63 B-8：统一为「幂等 + 同步释放 + 不再派 IDLE」，与另两内核对齐。
        // 原实现三处不一致：
        // ① 派发 IDLE（state = IDLE 先于 listener = null）—— 而另两内核都不派。
        //    更糟的是 PlayerControllerView.updatePlayPauseIcon 对 IDLE 的处理是
        //    `state == IDLE && host.kernelRef.isPlaying` —— 旧内核迟到的 IDLE 会拿
        //    **新**内核的 isPlaying 去决定图标方向。
        // ② 异步 post —— 旧实例在 post 窗口内仍持有 listener = session，native 回调
        //    （onError / onCompletion / onPrepared）到达就切源后弹一条无关的"播放失败"Toast。
        //    本类全部 release() 调用方都在主线程（PlaybackSession.releaseKernel ←
        //    playUrl / playPlaylist / castToCurrentStream / Activity onStop·onDestroy），
        //    所以同步释放是安全的，顺带把那个窗口关掉。
        // ③ 无 released 门卫 —— 与 Media3ControllerKernel 不对称。
        if (released) return
        released = true
        releasePlayer()
        listener = null
    }

    private fun releasePlayer() {
        stopPolling()
        mainHandler.removeCallbacks(reconnectRunnable) // R40：释放时撤销挂起中的重连
        player?.let { p ->
            try {
                p.stop()
            } catch (_: Exception) {
            }
            p.release()
        }
        player = null
    }

    // —— R40 直播重连（R47：判定改显式直播标志，见 ReconnectPolicy） ——

    /**
     * 当前实例时长（毫秒）：未就绪 / 实例已释放 / 异常时返回 -1（"时长未知"，按 <=0 处理）。
     * R50 恢复此读取：R47 曾整体删掉"实时读时长"只留 prepared 快照，moov 后置的 MP4 便无法纠正判定。
     */
    private fun currentDurationMsOrUnknown(): Long = try {
        player?.duration?.toLong() ?: -1L
    } catch (_: IllegalStateException) {
        -1L
    }

    private val reconnectRunnable = Runnable {
        // 重连 = 换新实例重 prepare 当前项（ijk 实例不可复用，同 doPrepare 惯例）
        // 优先队列当前项（连播中），回退 currentSource（单项播放路径）；
        // keepLiveFlag=true：R47 直播确认跨重连保留
        val src = playlist.getOrNull(playlistIndex) ?: currentSource
        if (src != null && state != KernelState.IDLE && state != KernelState.ENDED) {
            doPrepare(src, keepLiveFlag = true)
        }
    }

    private fun scheduleReconnect(delayMs: Long) {
        // R63 B-3：退避窗口内实例已死，500ms 轮询它只会持续对死实例取 currentPosition
        stopPolling()
        state = KernelState.BUFFERING // 给 UI 表现为"缓冲中"（含重连退避语义）
        mainHandler.postDelayed(reconnectRunnable, delayMs)
    }


    // —— KernelPlayer：控制 ——

    override fun play() {
        pendingPlayWhenReady = true
        val p = player ?: return
        mainHandler.post {
            // 换源/重连已把 player 换成新实例：对旧实例调 native 会命中已 release 的句柄（UAF），
            // 且 Kotlin 层 catch 不住 SIGSEGV。身份不符直接丢弃（起播由 pendingPlayWhenReady 兜底）。
            if (player !== p) return@post
            // R62：ENDED 对齐 Media3 语义（STATE_ENDED 时 play 回默认位置续播）——
            // 旧门卫只收 READY/PAUSED，播完后再点播放永久无响应
            if (state == KernelState.ENDED) {
                try {
                    p.seekTo(0)
                    p.start()
                    state = KernelState.PLAYING
                    startPolling()
                } catch (_: IllegalStateException) {
                }
                return@post
            }
            if (state == KernelState.READY || state == KernelState.PAUSED) {
                try {
                    p.start()
                    state = KernelState.PLAYING
                } catch (_: IllegalStateException) {
                }
            }
        }
    }

    override fun pause() {
        pendingPlayWhenReady = false
        val p = player ?: return
        mainHandler.post {
            if (player !== p) return@post // 同上：旧实例已 release，丢弃
            // R63 B-4：门卫从"只收 PLAYING"改为"native 可能正在跑的两个态"。
            //
            // 根因：ijk 的 MEDIA_INFO_BUFFERING_START/END 是**纯信息事件**——它们只改 state，
            // 从不调 p.pause()/p.start()（本文件 :502-508 实证），所以 BUFFERING 期间
            // **native 仍在出声**。旧门卫用 "state == PLAYING" 当 "native 在跑" 的代理，
            // 于是 BUFFERING 期的合法暂停被静默吞掉：声音继续，而
            // pendingPlayWhenReady 已被置 false → BUFFERING_END 把 state 映成 READY →
            // 控制器按"非 PLAYING"显示播放图标 → **UI 与实际出声反向**，比单纯吞操作更糟。
            //
            // 为什么用白名单而不是黑名单：native 可能处于运行态的集合就是
            // {PLAYING, BUFFERING}，白名单把这条不变量显式写出来，新增状态时会被迫表态。
            if (state == KernelState.PLAYING || state == KernelState.BUFFERING) {
                try {
                    p.pause()
                    state = KernelState.PAUSED
                } catch (_: IllegalStateException) {
                }
            }
            // 其余态（IDLE/PREPARING/READY/PAUSED/ENDED）不调 native：
            // 要么没有实例，要么 native 本来就没在跑——pendingPlayWhenReady=false 已兜住
            // "稍后不要自动起播"（onPrepared / BUFFERING_END 都读它）。
        }
    }

    override fun seekTo(positionMs: Long) {
        val p = player ?: return
        mainHandler.post {
            if (player !== p) return@post // 同上：旧实例已 release，p.seekTo 走 native 会崩
            try {
                p.seekTo(positionMs)
                // R62：ENDED 后拖进度条同样是恢复路径（对齐 Media3）：状态回 READY、轮询重启，
                // 否则进度/状态永久死路（起播仍由用户点播放/ pendingPlayWhenReady 决定）
                if (state == KernelState.ENDED) {
                    state = KernelState.READY
                    startPolling()
                }
            } catch (_: IllegalStateException) {
            }
        }
    }

    // SpeedSelectable 的核心入口；ijk 的 setSpeed 在 prepared 后才生效
    override fun setSpeed(speed: Float) {
        lastSpeed = speed // ijk 无查询接口，记忆值供 currentSpeed() 返回
        val p = player ?: return
        mainHandler.post {
            if (player !== p) return@post // 同上：旧实例已 release，丢弃
            try {
                p.setSpeed(speed)
            } catch (_: Exception) {
                // 未 prepared 或 native 不支持时静默（07 专题坑清单：ijk setSpeed 有前置条件）
            }
        }
    }

    override fun setVolume(left: Float, right: Float) {
        // ijkplayer 无双声道音量 API（06 草案差异表），no-op；系统音量手势在控制器层走 AudioManager
    }

    override fun setLooping(loop: Boolean) {
        // R63 B-11：补上身份守卫与异常防护——原实现是全文件唯一一处既无 `player !== p`
        // 守卫、又无 try/catch 的 native 调用（play/pause/seekTo/setSpeed 全都有）。
        // ijk 实例已被 release 后调 setOption 会命中已释放的 native 句柄。
        // 同时记忆该值，由 onPrepared 重投（ijk 的 loop 是 prepare 期 option，运行期设无效）。
        lastLoop = loop
        val p = player ?: return
        mainHandler.post {
            if (player !== p) return@post
            try {
                p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "loop", if (loop) 1 else 0)
            } catch (_: IllegalStateException) {
            }
        }
    }

    // —— KernelPlayer：查询 ——

    override val isPlaying: Boolean
        get() = try {
            player?.isPlaying == true
        } catch (_: IllegalStateException) {
            false
        }

    override val currentPositionMs: Long
        get() = try {
            player?.currentPosition ?: 0L
        } catch (_: IllegalStateException) {
            0L
        }

    override val durationMs: Long
        get() = try {
            // R63 B-10：补 coerceAtLeast(0)。ijk 的 getDuration() 未就绪/直播时返回
            // TIME_UNSET = **-1**，而 Media3ControllerKernel 与 CastKernel 都已
            // coerceAtLeast(0L)——ijk 单方面破坏"未知即 0"的隐含契约。
            // 当前所有消费方都有 `> 0` 守卫，暂无用户可见破坏，但未来任何新消费方
            // 只要写成 `durationMs != 0L` 就会踩。一行改动零风险。
            (player?.duration ?: 0L).coerceAtLeast(0L)
        } catch (_: IllegalStateException) {
            0L
        }

    override val bufferedPercentage: Int
        get() = bufferedPercent

    // —— KernelPlayer：渲染 ——

    override fun attachSurface(surface: Any?) {
        pendingSurface = surface as? Surface
        val p = player
        if (p != null) {
            mainHandler.post {
                // 换源/重连后 player 已换新实例：旧实例 setSurface 走 native 会崩；
                // 新实例的 pendingSurface 挂载由 doPrepare 末尾统一负责。
                if (player !== p) return@post
                p.setSurface(pendingSurface)
            }
        }
    }

    /** UI 接线入口：从 PlayerView 取出实际渲染视图并桥接 Surface（Media3 内核不走这条路）。
     *  view 可空：null 表示解绑（悬浮窗移除时调用），此时停止监听既有 Surface */
    override fun attachPlayerView(view: PlayerView?) {
        // R63 B-5：换 View 前**先摘旧宿主**。原实现直接覆盖 attachedHolder /
        // attachedTextureView，于是旧宿主上挂着的监听仍在：
        //   · 旧 SurfaceView 的 holderCallback 仍注册着（removeCallback 只作用在新 holder 上）
        //   · 旧 TextureView 的 surfaceTextureListener 也没清
        // 后果是开小窗（挂浮窗 View）→ 返回主界面（挂主 View）后，旧 SurfaceView 的
        // surfaceDestroyed 仍会回调 attachSurface(null)，把新 Surface 清掉 → **时序性黑屏**。
        // （另：R63 修了 MainActivity.exitFloat 传 null 导致本方法的 null 解绑分支
        //   全 App 不可达的问题——那条分支原先是死代码。）
        detachSurfaceHost()
        if (view == null) {
            attachSurface(null)
            return
        }
        when (val s = view.videoSurfaceView) {
            is TextureView -> {
                attachedTextureView = s
                if (s.isAvailable) {
                    attachSurface(Surface(s.surfaceTexture))
                } else {
                    s.surfaceTextureListener = textureListener
                }
            }
            is SurfaceView -> {
                val holder = s.holder
                attachedHolder = holder
                // R62：旧判 holder.surface != null 恒真（Surface 对象构造期即创建，未就绪只是
                // isValid=false）→ addCallback 分支不可达，小窗场景把未就绪 Surface 直交 native。
                // 改判 isValid，并先 removeCallback 防重复注册。
                holder.removeCallback(holderCallback)
                val surf = holder.surface
                if (surf != null && surf.isValid) {
                    attachSurface(surf)
                } else {
                    holder.addCallback(holderCallback)
                }
            }
            else -> Unit // 既非 SurfaceView 也非 TextureView：无可桥接的渲染视图，保持现状
        }
    }

    /**
     * R63 B-5：摘掉上一个渲染宿主上的全部监听。
     *
     * 换 View 与解绑（`attachPlayerView(null)`）两条路径共用，避免"只在新对象上
     * removeCallback、旧对象上留着"的破口。**不碰 Surface 本身**——渲染源的切换
     * 由 [attachSurface] 负责，这里只管监听器。
     */
    private fun detachSurfaceHost() {
        attachedHolder?.removeCallback(holderCallback)
        attachedTextureView?.surfaceTextureListener = null
        attachedHolder = null
        attachedTextureView = null
    }

    // R62：记录已接线的监听宿主，解绑（attachPlayerView(null)）时精确撤除
    private var attachedHolder: SurfaceHolder? = null
    private var attachedTextureView: TextureView? = null

    private val textureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
            attachSurface(Surface(st))
        }
        override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
        override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
            attachSurface(null)
            return true
        }
        override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
    }

    private val holderCallback = object : SurfaceHolder.Callback2 {
        override fun surfaceCreated(holder: SurfaceHolder) = attachSurface(holder.surface)
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
        override fun surfaceDestroyed(holder: SurfaceHolder) = attachSurface(null)
        override fun surfaceRedrawNeeded(holder: SurfaceHolder) {}
    }

    // —— KernelPlayer：事件 ——

    // 2026-11-08 R67：参数名由 `l` 改为 `listener`，与 KernelPlayer 接口一致。
    // 原名会触发编译期告警"The corresponding parameter in the supertype 'KernelPlayer'
    // is named 'listener'"——调用方若用**具名实参** setListener(listener = x) 会直接编译失败。
    override fun setListener(listener: KernelListener?) {
        this.listener = listener
    }

    // —— SpeedSelectable：档位与查询 ——

    override fun currentSpeed(): Float {
        // ijk 无查询接口，只能粗略返回内部记忆值；未设置过返回 1.0
        return lastSpeed
    }

    private var lastSpeed = 1.0f

    // R63 B-11：loop option 是 prepare 期读取，须记忆并由 onPrepared 重投（同 lastSpeed）
    private var lastLoop = false

    // —— 内部：ijk 离散回调 → KernelState 状态机（对照 Media3EventBridge 的 Media3 版） ——

    private fun onInfo(what: Int, extra: Int) {
        when (what) {
            IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                state = if (pendingPlayWhenReady) KernelState.PLAYING else KernelState.READY
            }
            IMediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                state = KernelState.BUFFERING
            }
            IMediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                bufferedPercent = 100
                state = if (pendingPlayWhenReady) KernelState.PLAYING else KernelState.READY
            }
            else -> Unit // extra 未用，保留参数签名
        }
    }

    private fun mapErrorCategory(what: Int): KernelError.Category = when (what) {
        IMediaPlayer.MEDIA_ERROR_IO -> KernelError.Category.NETWORK
        IMediaPlayer.MEDIA_ERROR_MALFORMED -> KernelError.Category.DECODE
        IMediaPlayer.MEDIA_ERROR_UNSUPPORTED -> KernelError.Category.UNSUPPORTED
        IMediaPlayer.MEDIA_ERROR_TIMED_OUT -> KernelError.Category.NETWORK
        else -> KernelError.Category.UNKNOWN
    }

    private fun emitError(category: KernelError.Category, code: Int?, message: String?) {
        listener?.onError(KernelError(category, code, message))
    }

    // —— 进度轮询（500ms 主线程模型，与 Media3 内核保持一致） ——

    private var polling = false

    private fun startPolling() {
        if (polling) return
        polling = true
        mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
    }

    private fun stopPolling() {
        polling = false
        mainHandler.removeCallbacks(pollRunnable)
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!polling) return
            listener?.onProgressChanged(currentPositionMs, bufferedPercent)
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }
}
