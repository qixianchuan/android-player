package com.atomcode.androidplayer.kernel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.BehindLiveWindowException

/**
 * Media3 (ExoPlayer) 内核实现——KernelPlayer 的第一个实现（V0.3）。
 *
 * 职责（docs/learning/03 R5 小结：内核实现 = 语义翻译层）：
 * - 把 ExoPlayer 事件翻译成 KernelState / KernelError / KernelListener
 * - 进度轮询收口在内核层（500ms 主线程），上层只消费 onProgressChanged
 * - prepare 前设置倍速需暂存补设（R5 实测 Exo 坑）
 * - BEHIND_LIVE_WINDOW 自愈：直播落后窗口时重新 prepare（官方推荐做法）
 */
class Media3Kernel(context: Context) : KernelPlayer {

    private val appContext = context.applicationContext

    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())

    private var listener: KernelListener? = null
    private var currentState: KernelState = KernelState.IDLE

    // R5 坑：prepare 前设置的倍速会被丢弃，暂存到 prepareAsync 后补设
    private var pendingSpeed: Float? = null

    private var pollingStarted = false

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (pollingStarted) {
                listener?.onProgressChanged(
                    exoPlayer.currentPosition.coerceAtLeast(0L),
                    exoPlayer.bufferedPercentage,
                )
                mainHandler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
    }

    private val exoListener = object : Player.Listener {

        override fun onPlaybackStateChanged(playbackState: Int) {
            translateState(playbackState, exoPlayer.playWhenReady)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            translateState(exoPlayer.playbackState, playWhenReady)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // R3 结论：isPlaying = READY + playWhenReady + 无抑制，直接作为 PLAYING 依据
            if (isPlaying) setState(KernelState.PLAYING)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            // R1/R5 坑：旋转角必须透传，否则录屏视频比例错误
            listener?.onVideoSizeChanged(videoSize.width, videoSize.height, videoSize.unappliedRotationDegrees)
        }

        override fun onPlayerError(error: PlaybackException) {
            // R3：错误回调先于状态切换触发；失败后想重试直接再 prepare()
            listener?.onError(translateError(error))
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                // seek 后立刻推一次进度，UI 不用等下一个轮询周期
                listener?.onProgressChanged(newPosition.positionMs, exoPlayer.bufferedPercentage)
            }
        }
    }

    init {
        exoPlayer.addListener(exoListener)
    }

    // —— KernelPlayer：生命周期 ——

    override fun prepare(source: KernelMediaSource) {
        val builder = MediaItem.Builder()
            .setUri(source.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(source.uri.substringAfterLast('/')).build())
        source.mimeType?.let { builder.setMimeType(it) }
        exoPlayer.setMediaItem(builder.build())
        pendingSpeed?.let {
            exoPlayer.playbackParameters = PlaybackParameters(it)
            pendingSpeed = null
        }
        setState(KernelState.PREPARING)
        exoPlayer.prepare()
        startPolling()
    }

    override fun release() {
        stopPolling()
        exoPlayer.removeListener(exoListener)
        exoPlayer.release()
        listener = null
        setState(KernelState.IDLE)
    }

    // —— 控制 ——

    override fun play() = exoPlayer.play()

    override fun pause() = exoPlayer.pause()

    override fun seekTo(positionMs: Long) {
        exoPlayer.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun setSpeed(speed: Float) {
        if (exoPlayer.playbackState == Player.STATE_IDLE) {
            pendingSpeed = speed // prepare 前暂存
        } else {
            exoPlayer.playbackParameters = PlaybackParameters(speed)
        }
    }

    override fun setVolume(left: Float, right: Float) {
        exoPlayer.volume = (left + right) / 2f
    }

    override fun setLooping(loop: Boolean) {
        exoPlayer.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    // —— 查询 ——

    override val isPlaying: Boolean get() = exoPlayer.isPlaying

    override val currentPositionMs: Long get() = exoPlayer.currentPosition.coerceAtLeast(0L)

    override val durationMs: Long get() = exoPlayer.duration.coerceAtLeast(0L)

    override val bufferedPercentage: Int get() = exoPlayer.bufferedPercentage

    // —— 渲染 ——

    override fun attachSurface(surface: Any?) {
        exoPlayer.setVideoSurface(surface as? Surface)
    }

    // —— 事件 ——

    override fun setListener(listener: KernelListener?) {
        this.listener = listener
    }

    // —— 内部：状态翻译 ——

    private fun translateState(playbackState: Int, playWhenReady: Boolean) {
        val newState = when (playbackState) {
            Player.STATE_IDLE -> KernelState.IDLE
            Player.STATE_BUFFERING -> KernelState.BUFFERING
            Player.STATE_READY -> if (playWhenReady) KernelState.PLAYING else KernelState.PAUSED
            Player.STATE_ENDED -> KernelState.ENDED
            else -> KernelState.IDLE
        }
        setState(newState)
    }

    private fun setState(newState: KernelState) {
        if (newState == currentState) return
        currentState = newState
        listener?.onStateChanged(newState)
    }

    // —— 内部：错误翻译（分类学见 06 草案 / iPlayer 错误码） ——

    private fun translateError(error: PlaybackException): KernelError {
        val cause = error.cause
        return when {
            isNetworkCause(cause) -> KernelError(KernelError.Category.NETWORK, error.errorCode, error.message)
            cause is BehindLiveWindowException -> {
                recoverBehindLiveWindow()
                KernelError(KernelError.Category.PROTOCOL, error.errorCode, "behind live window, recovered")
            }
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> {
                KernelError(KernelError.Category.DECODE, error.errorCode, error.message)
            }
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> {
                KernelError(KernelError.Category.PROTOCOL, error.errorCode, error.message)
            }
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> {
                KernelError(KernelError.Category.NETWORK, error.errorCode, error.message)
            }
            else -> KernelError(KernelError.Category.UNKNOWN, error.errorCode, error.message)
        }
    }

    private fun isNetworkCause(cause: Throwable?): Boolean {
        var c: Throwable? = cause
        while (c != null) {
            if (c is java.io.IOException) return true
            c = c.cause
        }
        return false
    }

    /** 直播落后窗口（BEHIND_LIVE_WINDOW）：官方推荐直接重新 prepare 回到最新窗口 */
    private fun recoverBehindLiveWindow() {
        exoPlayer.seekToDefaultPosition()
        exoPlayer.prepare()
    }

    // —— 内部：进度轮询（收口在内核层，docs/learning/06 §五） ——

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
