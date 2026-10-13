package com.atomcode.androidplayer.kernel

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlayerTransferState
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.atomcode.androidplayer.playback.PlaybackService
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackInfo
import com.google.common.util.concurrent.MoreExecutors

/**
 * 经 MediaController 驱动 PlaybackService 的 KernelPlayer 实现（V0.4）。
 *
 * - 播放器实例归 PlaybackService 所有（后台播放/通知栏控制的前提）
 * - MediaController 异步连接：prepare/play 前须等 onConnected 回调
 * - 事件经 Media3EventBridge 翻译成 KernelState/KernelError
 * - 进度轮询收口在本层（500ms 主线程模型）
 */
class Media3ControllerKernel(context: Context) : KernelPlayer, TrackSelectable, SpeedSelectable, PlaylistSelectable, MuteSelectable, PlayerViewAttachable, TransferStateSelectable {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var controller: MediaController? = null
    private var listener: KernelListener? = null

    // 渲染挂载：连接成功后自动把 MediaController 挂给 PlayerView（同进程直接渲染）
    private var playerView: androidx.media3.ui.PlayerView? = null

    // 滤镜模式（V0.5）：Surface 可能在 Controller 连接完成前就绪，需暂存待连接后挂载
    private var pendingSurface: Surface? = null

    /** 挂 PlayerView（R38 经 PlayerViewAttachable 统一签名；null = 解绑）
     *  R62：旧实现只赋 view.player——同一 controller 实例回挂时 PlayerView.setPlayer() 命中
     *  同实例早退（官方源码首行 if (this.player == player) return），surfaceController 不会
     *  重新接管渲染，滤镜 Surface 也从未清除 → 关滤镜/退小窗后主界面黑屏。
     *  先显式解绑（player = null + setVideoSurface(null)）再回挂，绕开早退。 */
    override fun attachPlayerView(view: androidx.media3.ui.PlayerView?) {
        playerView?.player = null
        view?.player = null // 同实例也先解绑，下面的回挂才会真正重接渲染
        controller?.setVideoSurface(null) // 丢掉滤镜 Surface，回到 PlayerView 自管渲染
        pendingSurface = null
        playerView = view
        view?.player = controller
    }
    private var currentState: KernelState = KernelState.IDLE
    private var pollingStarted = false
    private var pendingPrepare: PendingPrepare? = null
    private var pendingPlaylist: PendingPlaylist? = null

    /** 已释放标志：release 后到达的连接/回调一律不再接手（R45 连接竞态修复） */
    private var released = false

    /** 进行中的连接（持有以便 release 时收尾） */
    private var connecting: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    /** 连接未就绪期间累积的 ready 回调（连接成功后按注册顺序派发） */
    private val pendingReady = mutableListOf<() -> Unit>()

    private data class PendingPrepare(val source: KernelMediaSource, val playWhenReady: Boolean)
    private data class PendingPlaylist(val items: List<KernelMediaSource>, val startIndex: Int)

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!pollingStarted) return
            controller?.let { c ->
                listener?.onProgressChanged(
                    c.currentPosition.coerceAtLeast(0L),
                    c.bufferedPercentage,
                )
            }
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private val controllerListener = object : Player.Listener {

        override fun onPlaybackStateChanged(playbackState: Int) {
            val c = controller ?: return
            setState(Media3EventBridge.stateOf(playbackState, c.playWhenReady))
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val c = controller ?: return
            setState(Media3EventBridge.stateOf(c.playbackState, playWhenReady))
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) setState(KernelState.PLAYING)
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            listener?.onVideoSizeChanged(videoSize.width, videoSize.height, videoSize.unappliedRotationDegrees)
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            listener?.onError(
                Media3EventBridge.translateError(error) {
                    // 直播自愈：回默认位置重新 prepare
                    controller?.let { c ->
                        c.seekToDefaultPosition()
                        c.prepare()
                    }
                }
            )
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // R11 列表切换：AUTO 连播 / SEEK 跳转 / PLAYLIST_CHANGED 重建 / REPEAT，统一转发下标
            listener?.onMediaItemChanged(controller?.currentMediaItemIndex ?: -1)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            // 只转发"同一项内的 seek"。跨项跳转（next/previous/selectIndex → seekTo(idx,0)）
            // 会以 positionMs=0 派发，且早于 onMediaItemTransition——此时会话的 currentMediaId
            // 仍是旧项，会把旧项进度缓冲覆盖成 0，紧接着落盘时误删旧项断点+历史（R51 走查 P1）。
            // 跨项后的新项进度由 500ms 轮询自然回填，无需在此转发。
            if (reason == Player.DISCONTINUITY_REASON_SEEK &&
                oldPosition.mediaItemIndex == newPosition.mediaItemIndex
            ) {
                listener?.onProgressChanged(newPosition.positionMs, controller?.bufferedPercentage ?: 0)
            }
        }
    }

    /**
     * 异步连接 Service；connected 后回调 onReady（主线程）。重复调用幂等。
     *
     * R45 修复连接竞态：`buildAsync` 的 future 必须被持有——
     * - 同一内核并发 connect（pendingPlaylist + pendingPrepare 两条路径）时复用同一次连接，
     *   ready 回调按注册顺序统一派发（旧实现每次 connect 都新建一个 MediaController，
     *   除最后一个外全部泄漏，且会互相覆盖 controller 字段）；
     * - release() 后到达的连接回调不再接手，并由 [MediaController.releaseFuture] 收尾，
     *   避免快速切源时留下无人释放的活控制器（旧实现每次快速切源泄漏一个）。
     */
    fun connect(onReady: () -> Unit) {
        if (controller != null) {
            onReady()
            return
        }
        if (released) return
        pendingReady += onReady
        if (connecting != null) return // 连接已在进行中，回调会随该次连接一起派发
        val token = SessionToken(appContext, android.content.ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        connecting = future
        future.addListener({
            connecting = null
            if (released) return@addListener // release() 已 releaseFuture 收尾，这里不再接手
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) {
                pendingReady.clear()
                listener?.onError(KernelError(KernelError.Category.UNKNOWN, null, "MediaController connect failed"))
                return@addListener
            }
            controller = c
            c.addListener(controllerListener)
            playerView?.player = c
            // 滤镜模式：连接完成后再挂暂存的 SurfaceTexture Surface（覆盖 PlayerView 渲染）
            pendingSurface?.let { c.setVideoSurface(it) }
            val ready = pendingReady.toList()
            pendingReady.clear()
            ready.forEach { it() }
        }, MoreExecutors.directExecutor())
    }

    // —— PlaylistSelectable（R11）：Media3 原生 timeline 映射 ——

    override fun setPlaylist(items: List<KernelMediaSource>, startIndex: Int) {
        val c = controller
        if (c == null) {
            // 连接未就绪：暂存，连接回调后执行（与 pendingPrepare 同款机制）
            pendingPlaylist = PendingPlaylist(items, startIndex)
            connect {
                pendingPlaylist?.let { p ->
                    pendingPlaylist = null
                    doSetPlaylist(p.items, p.startIndex)
                }
            }
            return
        }
        doSetPlaylist(items, startIndex)
    }

    private fun doSetPlaylist(items: List<KernelMediaSource>, startIndex: Int) {
        val c = controller ?: return
        // R51 对齐 ijk 侧 R45 守卫：空列表或 startIndex 越界会让 setMediaItems 抛
        // IndexOutOfBoundsException 崩主线程（Media3 assertIndexInRange：index 须 0<=i<size）。
        if (items.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, items.size - 1)
        val mediaItems = items.map { buildMediaItem(it) }
        // 三参重载：起播 safeIndex 项、起始位置 = 该项断点（其余项从头播）
        val startPos = items[safeIndex].startPositionMs.coerceAtLeast(0L)
        c.setMediaItems(mediaItems, safeIndex, startPos)
        setState(KernelState.PREPARING)
        c.prepare()
        c.play()
        startPolling()
    }

    override fun next(): Boolean {
        val c = controller ?: return false
        // R54：直读 timeline（旧手工 playlistSize 字段在单项 prepare 路径不更新，违反 itemCount 契约）
        if (c.currentMediaItemIndex + 1 >= c.mediaItemCount) return false
        c.seekTo(c.currentMediaItemIndex + 1, 0L)
        return true
    }

    override fun previous(): Boolean {
        val c = controller ?: return false
        val idx = c.currentMediaItemIndex
        if (idx <= 0) return false
        c.seekTo(idx - 1, 0L)
        return true
    }

    override val currentIndex: Int
        get() = controller?.currentMediaItemIndex ?: -1

    override val itemCount: Int
        get() = controller?.mediaItemCount ?: 0 // R54：直读 timeline，三项路径同源

    override fun selectIndex(index: Int) {
        val c = controller ?: return
        if (index !in 0 until c.mediaItemCount) return // R54：直接 timeline
        c.seekTo(index, 0L) // SEEK 语义，timeline 不重建
    }

    // —— TransferStateSelectable（R59）：MediaController 也是 Player，快照/恢复同源 ——

    @androidx.media3.common.util.UnstableApi
    override fun exportTransferState(): PlayerTransferState? {
        val c = controller ?: return null
        // R63 B-7：补空 timeline 守卫。R62 把这个守卫加在了 CastKernel 导出侧，
        // 而 `session.kernel is CastKernel` 蕴含 castMode==true（exitCast 会先
        // releaseKernel 再 playUrl）、enterCast 又以 `if (castMode) return` 开头
        // → **CastKernel.exportTransferState 全仓永远不会被调用**，R62 新加的守卫是死代码；
        // 真正被调用的本实现却没有守卫。
        // 后果链：空 timeline 快照 → mediaItems 为空 → PlaybackSession 的
        // `all { scheme in http/https }` 对空列表是 vacuous truth（javap 确认
        // getMediaItems() 返回 ImmutableList）→ 守卫不生效 → CastKernel
        // "转移成功" → 无内容可播且不回退。与 R62 报告描述的 A2 症状同一个，只是换了侧。
        if (c.mediaItemCount == 0) return null
        return PlayerTransferState.fromPlayer(c)
    }

    @androidx.media3.common.util.UnstableApi
    override fun importTransferState(state: PlayerTransferState): Boolean {
        val c = controller ?: return false
        state.setToPlayer(c)
        // playWhenReady 已随状态恢复；prepare 后按语义加载/起播
        c.prepare()
        startPolling() // R62：转移路径不走 doPrepare/doSetPlaylist，不补轮询则进度条/AB/断点全静默（R54 同类问题）
        return true
    }

    // —— TrackSelectable（06 草案 §四）：Media3 的 TrackSelection 能力映射 ——
    // 映射与选择参数构造是纯逻辑，收口 TrackSelectionMapper（R45，纳入测试网）

    override fun availableTracks(): List<TrackInfo> {
        val c = controller ?: return emptyList()
        val tracks = c.currentTracks
        if (!tracks.isTypeSupported(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
            return emptyList()
        }
        return TrackSelectionMapper.availableTracks(tracks)
    }

    override fun selectTrack(track: TrackInfo?) {
        val c = controller ?: return
        if (track == null) {
            // 恢复自动选择：清掉所有 Override + 解禁禁用的类型（否则上次手动选轨仍生效）
            c.trackSelectionParameters = TrackSelectionMapper.autoSelect(c.trackSelectionParameters)
            return
        }
        // TrackInfo.index 是 groups 下标（组内轨另由 trackIndex 定位），越界/类型不符时映射器原样返回
        c.setTrackSelectionParameters(
            TrackSelectionMapper.select(
                tracks = c.currentTracks,
                current = c.trackSelectionParameters,
                groupIndex = track.index,
                trackIndex = track.trackIndex,
                expectedType = track.type, // R62：UI 枚举与点击之间 manifest 可能刷新重排，按类型把关防锁错轨
            )
        )
    }

    // —— SpeedSelectable：查询（setSpeed 在 KernelPlayer 核心接口，勿在此重复定义） ——

    override fun currentSpeed(): Float = controller?.playbackParameters?.speed ?: 1.0f

    // —— MuteSelectable（R32c，media3 1.9+ Player.mute()/unmute() 官方设备静音） ——

    override fun isMuted(): Boolean = controller?.isDeviceMuted ?: false

    override fun setMuted(muted: Boolean) {
        val c = controller ?: return
        if (muted) c.mute() else c.unmute()
    }

    // —— KernelPlayer：生命周期 ——

    override fun prepare(source: KernelMediaSource) {
        val c = controller
        if (c == null) {
            // 连接未就绪：先暂存，连接回调后执行（UI 层无需感知异步性）
            pendingPrepare = PendingPrepare(source, playWhenReady = true)
            connect {
                pendingPrepare?.let { pending ->
                    pendingPrepare = null
                    doPrepare(pending.source, pending.playWhenReady)
                }
            }
            return
        }
        doPrepare(source, playWhenReady = true)
    }

    private fun doPrepare(source: KernelMediaSource, playWhenReady: Boolean) {
        val c = controller ?: return
        val item = buildMediaItem(source)
        if (source.startPositionMs > 0L) {
            c.setMediaItem(item, source.startPositionMs)
        } else {
            c.setMediaItem(item)
        }
        setState(KernelState.PREPARING)
        c.prepare()
        if (playWhenReady) c.play()
        startPolling()
    }

    /** KernelMediaSource → MediaItem（列表/单项两条路径共用，含外挂字幕配置） */
    private fun buildMediaItem(source: KernelMediaSource): MediaItem {
        val builder = MediaItem.Builder()
            .setUri(source.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(source.uri.substringAfterLast('/')).build())
        source.mimeType?.let { builder.setMimeType(it) }
        // 外挂字幕（07 专题四）：MIME 必填，选中的默认标记 SELECTION_FLAG_DEFAULT
        source.subtitleUri?.let { subUri ->
            source.subtitleMimeType?.let { subMime ->
                builder.setSubtitleConfigurations(
                    listOf(
                        MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUri))
                            .setMimeType(subMime)
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .build()
                    )
                )
            }
        }
        return builder.build()
    }

    override fun release() {
        // 2026-10-13 R66：补幂等门卫。R63 B-8 声明把三家 release 统一为「幂等 + 同步释放 +
        // 不再派 IDLE」，实际只给 IjkPlayerKernel / CastKernel 补了 `if (released) return`，
        // 漏了本类——「同族路径漏网」第四例。当前会话层 release 后即置 null 故不可达，
        // 但 MediaController.release() 对已 release 实例的二次调用语义未定义，不该依赖。
        if (released) return
        stopPolling()
        released = true
        pendingReady.clear()
        // 连接尚未完成：交 releaseFuture 收尾（完成后立即释放，不留活控制器）
        connecting?.let { runCatching { MediaController.releaseFuture(it) } }
        connecting = null
        pendingPrepare = null
        pendingPlaylist = null
        controller?.let { c ->
            c.removeListener(controllerListener)
            // 只断开连接，播放交给 Service 管理（后台续播由 Service 决定）
            c.release()
        }
        controller = null
        playerView?.player = null
        playerView = null
        listener = null
        setState(KernelState.IDLE)
    }

    // —— 控制 ——

    override fun play() {
        controller?.play()
    }

    override fun pause() {
        controller?.pause()
    }

    override fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun setSpeed(speed: Float) {
        // Media3 1.4.1 无 buildUpon()，withSpeed 返回保留其余参数的副本
        val c = controller ?: return
        c.playbackParameters = c.playbackParameters.withSpeed(speed)
    }

    override fun setVolume(left: Float, right: Float) {
        controller?.volume = (left + right) / 2f
    }

    override fun setLooping(loop: Boolean) {
        controller?.repeatMode =
            if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    // —— 查询 ——

    override val isPlaying: Boolean get() = controller?.isPlaying ?: false

    override val currentPositionMs: Long get() = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L

    override val durationMs: Long get() = controller?.duration?.coerceAtLeast(0L) ?: 0L

    override val bufferedPercentage: Int get() = controller?.bufferedPercentage ?: 0

    // —— 渲染（PlayerView.player = MediaController 即可，同进程直接渲染）——

    override fun attachSurface(surface: Any?) {
        pendingSurface = surface as? Surface
        // controller 未连接时暂存，connect 回调后挂载（滤镜 Surface 常早于连接就绪）
        controller?.setVideoSurface(pendingSurface)
    }

    // —— 事件 ——

    override fun setListener(listener: KernelListener?) {
        this.listener = listener
    }

    private fun setState(newState: KernelState) {
        if (newState == currentState) return
        val previous = currentState
        currentState = newState
        // R63 B-12：ENDED 后停轮询（IjkPlayerKernel 早就这么做，media3/cast 原先不停）。
        // 注：断点不受影响——ENDED 时 position == duration，PlaybackPositionStore 的
        // >95% 规则本就兜住；这是内核层的正确性问题，不是数据安全问题。
        if (newState == KernelState.ENDED) stopPolling()
        // 2026-10-13 走查 K-3：**恢复路径**。只停不恢复会让"播完 → 重播/拖进度条"后
        // 进度条/时间码/AB/断点全部静默冻结（视频实际在播）——ijk 内核对 ENDED 的
        // play()/seekTo() 有显式重启（IjkPlayerKernel.kt:364-373/421-424），此处对齐。
        // 模拟器实证（2026-10-13，testsrc 20s）：播完→重播→tick 恢复（pos 0→19498），
        // UI 时间码 00:19→00:02→00:06 持续推进，按钮图标恢复"暂停"。
        if (PollingPolicy.shouldRestartAfterEnded(previous, newState)) startPolling()
        listener?.onStateChanged(newState)
    }

    private fun startPolling() {
        if (pollingStarted) return
        pollingStarted = true
        mainHandler.post(progressRunnable)
    }

    private fun stopPolling() {
        pollingStarted = false
        mainHandler.removeCallbacks(progressRunnable)
    }

    companion object {
        private const val POLL_INTERVAL_MS = 500L
    }
}
