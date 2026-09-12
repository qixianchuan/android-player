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
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.atomcode.androidplayer.playback.PlaybackService
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackInfo
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackType
import com.google.common.util.concurrent.MoreExecutors

/**
 * 经 MediaController 驱动 PlaybackService 的 KernelPlayer 实现（V0.4）。
 *
 * - 播放器实例归 PlaybackService 所有（后台播放/通知栏控制的前提）
 * - MediaController 异步连接：prepare/play 前须等 onConnected 回调
 * - 事件经 Media3EventBridge 翻译成 KernelState/KernelError
 * - 进度轮询收口在本层（500ms 主线程模型）
 */
class Media3ControllerKernel(context: Context) : KernelPlayer, TrackSelectable, SpeedSelectable, PlaylistSelectable, MuteSelectable, PlayerViewAttachable {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var controller: MediaController? = null
    private var listener: KernelListener? = null

    // 渲染挂载：连接成功后自动把 MediaController 挂给 PlayerView（同进程直接渲染）
    private var playerView: androidx.media3.ui.PlayerView? = null

    // 滤镜模式（V0.5）：Surface 可能在 Controller 连接完成前就绪，需暂存待连接后挂载
    private var pendingSurface: Surface? = null

    /** 挂 PlayerView（R38 经 PlayerViewAttachable 统一签名；null = 解绑） */
    override fun attachPlayerView(view: androidx.media3.ui.PlayerView?) {
        playerView = view
        pendingSurface = null // 回到 PlayerView 自管渲染，丢弃滤镜 Surface
        view?.player = controller
    }
    private var currentState: KernelState = KernelState.IDLE
    private var pollingStarted = false
    private var pendingPrepare: PendingPrepare? = null
    private var pendingPlaylist: PendingPlaylist? = null
    private var playlistSize = 0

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
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                listener?.onProgressChanged(newPosition.positionMs, controller?.bufferedPercentage ?: 0)
            }
        }
    }

    /** 异步连接 Service；connected 后回调 onReady（主线程）。重复调用幂等。 */
    fun connect(onReady: () -> Unit) {
        if (controller != null) {
            onReady()
            return
        }
        val token = SessionToken(appContext, android.content.ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) {
                listener?.onError(KernelError(KernelError.Category.UNKNOWN, null, "MediaController connect failed"))
                return@addListener
            }
            controller = c
            c.addListener(controllerListener)
            playerView?.player = c
            // 滤镜模式：连接完成后再挂暂存的 SurfaceTexture Surface（覆盖 PlayerView 渲染）
            pendingSurface?.let { c.setVideoSurface(it) }
            onReady()
        }, MoreExecutors.directExecutor())
    }

    // —— PlaylistSelectable（R11）：Media3 原生 timeline 映射 ——

    override fun setPlaylist(items: List<KernelMediaSource>, startIndex: Int) {
        playlistSize = items.size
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
        val mediaItems = items.map { buildMediaItem(it) }
        // 三参重载：起播 startIndex 项、起始位置 = 该项断点（其余项从头播）
        val startPos = items.getOrNull(startIndex)?.startPositionMs?.coerceAtLeast(0L) ?: 0L
        c.setMediaItems(mediaItems, startIndex, startPos)
        setState(KernelState.PREPARING)
        c.prepare()
        c.play()
        startPolling()
    }

    override fun next(): Boolean {
        val c = controller ?: return false
        val idx = c.currentMediaItemIndex
        if (idx + 1 >= playlistSize) return false
        c.seekTo(idx + 1, 0L)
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
        get() = playlistSize

    override fun selectIndex(index: Int) {
        val c = controller ?: return
        if (index !in 0 until playlistSize) return
        c.seekTo(index, 0L) // SEEK 语义，timeline 不重建
    }

    // —— TrackSelectable（06 草案 §四）：Media3 的 TrackSelection 能力映射 ——

    override fun availableTracks(): List<TrackInfo> {
        val c = controller ?: return emptyList()
        val tracks = c.currentTracks
        if (!tracks.isTypeSupported(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
            return emptyList()
        }
        val result = mutableListOf<TrackInfo>()
        tracks.groups.forEachIndexed { groupIndex, group ->
            val type = when (group.type) {
                C.TRACK_TYPE_VIDEO -> TrackType.VIDEO
                C.TRACK_TYPE_AUDIO -> TrackType.AUDIO
                C.TRACK_TYPE_TEXT -> TrackType.TEXT
                else -> return@forEachIndexed
            }
            // 一组 = 一个渲染器的可选轨道集合，label 取第一条轨的格式名
            val format = group.getTrackFormat(0)
            val label = when (type) {
                TrackType.VIDEO -> format.label?.takeIf { it.isNotBlank() }
                    ?: "${format.width}x${format.height}"
                TrackType.AUDIO -> format.language?.takeIf { it.isNotBlank() }
                    ?: format.label?.takeIf { it.isNotBlank() }
                    ?: "audio"
                TrackType.TEXT -> format.label?.takeIf { it.isNotBlank() }
                    ?: format.language?.takeIf { it.isNotBlank() }
                    ?: "subtitle"
            }
            result.add(TrackInfo(type, groupIndex, label, group.isSelected))
        }
        return result
    }

    override fun selectTrack(index: Int?) {
        val c = controller ?: return
        if (index == null) {
            // 恢复自动选择：清掉所有 Override + 解禁禁用的类型（否则上次手动选轨仍生效）
            c.trackSelectionParameters = c.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setDisabledTrackTypes(emptySet())
                .build()
            return
        }
        // TrackInfo.index 是 groups 下标（可能大于 availableTracks 列表下标），
        // 所以这里必须用 groups 校验，不能用列表下标
        if (index !in c.currentTracks.groups.indices) return
        c.setTrackSelectionParameters(selectingGroup(c, index))
    }

    /** 构建"仅选中 index 组"的选择参数（同类型组间互斥，跨类型互不影响） */
    private fun selectingGroup(c: MediaController, index: Int): androidx.media3.common.TrackSelectionParameters {
        val targetGroup = c.currentTracks.groups.getOrNull(index) ?: return c.trackSelectionParameters
        // Tracks.Group 是 TrackGroup 的包装类（非子类），需 mediaTrackGroup 取底层对象；
        // 单轨 Override：选中组内 0 号轨
        val override = androidx.media3.common.TrackSelectionOverride(targetGroup.mediaTrackGroup, 0)
        val disabledTypes = mutableListOf<Int>()
        c.currentTracks.groups.forEachIndexed { i, group ->
            if (i != index && group.type == targetGroup.type) {
                disabledTypes += group.type
            }
        }
        return c.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(targetGroup.type)
            .addOverride(override)
            .setDisabledTrackTypes(disabledTypes.distinct().toSet())
            .build()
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
        stopPolling()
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
        currentState = newState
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
