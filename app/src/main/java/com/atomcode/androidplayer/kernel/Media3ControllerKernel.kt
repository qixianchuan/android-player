package com.atomcode.androidplayer.kernel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.atomcode.androidplayer.playback.PlaybackService
import com.google.common.util.concurrent.MoreExecutors

/**
 * 经 MediaController 驱动 PlaybackService 的 KernelPlayer 实现（V0.4）。
 *
 * - 播放器实例归 PlaybackService 所有（后台播放/通知栏控制的前提）
 * - MediaController 异步连接：prepare/play 前须等 onConnected 回调
 * - 事件经 Media3EventBridge 翻译成 KernelState/KernelError
 * - 进度轮询收口在本层（500ms 主线程模型）
 */
class Media3ControllerKernel(context: Context) : KernelPlayer {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var controller: MediaController? = null
    private var listener: KernelListener? = null

    // 渲染挂载：连接成功后自动把 MediaController 挂给 PlayerView（同进程直接渲染）
    private var playerView: androidx.media3.ui.PlayerView? = null

    fun attachPlayerView(view: androidx.media3.ui.PlayerView?) {
        playerView = view
        view?.player = controller
    }
    private var currentState: KernelState = KernelState.IDLE
    private var pollingStarted = false
    private var pendingPrepare: PendingPrepare? = null

    private data class PendingPrepare(val source: KernelMediaSource, val playWhenReady: Boolean)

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
            onReady()
        }, MoreExecutors.directExecutor())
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
        val builder = MediaItem.Builder()
            .setUri(source.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(source.uri.substringAfterLast('/')).build())
        source.mimeType?.let { builder.setMimeType(it) }
        val item = builder.build()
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
        controller?.playbackParameters = androidx.media3.common.PlaybackParameters(speed)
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
        controller?.setVideoSurface(surface as? Surface)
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
