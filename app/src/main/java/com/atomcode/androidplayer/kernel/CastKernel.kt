package com.atomcode.androidplayer.kernel

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.PlayerTransferState
import androidx.media3.common.util.UnstableApi
import androidx.media3.cast.CastPlayer
import com.google.android.gms.cast.framework.CastContext

/**
 * Cast 第三内核（R15，服务 V0.6 投屏）：
 * - CastPlayer 实现 Player 接口 → 经适配收口进 KernelPlayer 抽象，
 *   "最小稳定核心"的第三次验证（前两次：Media3、ijk）
 * - 渲染发生在接收端（电视）：attachSurface 为 no-op，本地 PlayerView 置空
 * - 状态映射复用 Media3 语义（CastPlayer 本就是 Player 实现）
 * - 能力边界：仅网络流可投（接收端拿不到手机本地 content:// 文件）；字幕/轨道
 *   切换不实现（Default Receiver 弱支持，能力探测自动隐藏）
 */
@UnstableApi
class CastKernel(context: Context) : KernelPlayer, SpeedSelectable, TransferStateSelectable {

    private val castPlayer = CastPlayer(CastContext.getSharedInstance(context))
    private var listener: KernelListener? = null

    // R54：投屏进度轮询——CastPlayer 不派发周期性进度事件，不轮询则进度条/AB 循环/断点全静默
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var polling = false

    private val playerListener = object : Player.Listener {

        override fun onPlaybackStateChanged(playbackState: Int) {
            emitState(playbackState)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            emitState(castPlayer.playbackState)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) listener?.onStateChanged(KernelState.PLAYING)
        }

        // R62：投屏连播换项必须派发——会话层的 currentMediaId/旧项断点落盘/AB 重置
        // 只由 onMediaItemChanged 驱动，不接则进度全记到首项 mediaId 上（断点错乱）
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            listener?.onMediaItemChanged(castPlayer.currentMediaItemIndex)
        }

        override fun onPlayerError(error: PlaybackException) {
            // 投屏错误多与网络/接收端相关，统一 NETWORK 分类（细分待专题）
            listener?.onError(KernelError(KernelError.Category.NETWORK, error.errorCode, error.message))
        }
    }

    init {
        castPlayer.addListener(playerListener)
    }

    private fun emitState(playbackState: Int) {
        // R54：复用 Media3EventBridge.stateOf——原手写映射把 READY+!playWhenReady 映成
        // READY（缺 PAUSED），CastPlayer 本就是 Player 实现，映射必须与 media3 内核同源
        listener?.onStateChanged(Media3EventBridge.stateOf(playbackState, castPlayer.playWhenReady))
    }

    // —— KernelPlayer：生命周期 ——

    override fun prepare(source: KernelMediaSource) {
        val item = MediaItem.fromUri(source.uri)
        if (source.startPositionMs > 0L) {
            castPlayer.setMediaItem(item, source.startPositionMs)
        } else {
            castPlayer.setMediaItem(item)
        }
        castPlayer.prepare()
        castPlayer.play()
        startPolling() // R54
    }

    override fun release() {
        stopPolling() // R54
        castPlayer.removeListener(playerListener)
        castPlayer.release()
        listener = null
    }

    // —— KernelPlayer：控制 ——

    override fun play() {
        castPlayer.play()
    }

    override fun pause() {
        castPlayer.pause()
    }

    override fun seekTo(positionMs: Long) {
        castPlayer.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun setSpeed(speed: Float) {
        castPlayer.playbackParameters = castPlayer.playbackParameters.withSpeed(speed)
    }

    override fun setVolume(left: Float, right: Float) {
        // 远端音量（0~1 标量，无声道分离——与 ijk 双声道 no-op 同款能力边界）
        castPlayer.volume = (left + right) / 2f
    }

    override fun setLooping(loop: Boolean) {
        castPlayer.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    // —— KernelPlayer：查询 ——

    override val isPlaying: Boolean
        get() = castPlayer.isPlaying

    override val currentPositionMs: Long
        get() = castPlayer.currentPosition.coerceAtLeast(0L)

    override val durationMs: Long
        get() = castPlayer.duration.coerceAtLeast(0L)

    override val bufferedPercentage: Int
        get() = castPlayer.bufferedPercentage

    // —— KernelPlayer：渲染（远端渲染，本地 Surface 不参与） ——

    override fun attachSurface(surface: Any?) {
        // no-op：画面在接收端输出
    }

    // —— KernelPlayer：事件 ——

    override fun setListener(listener: KernelListener?) {
        this.listener = listener
    }

    // —— SpeedSelectable ——

    override fun currentSpeed(): Float = castPlayer.playbackParameters.speed

    override val speedPresets: List<Float>
        get() = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f) // Default Receiver 实测上限 2x

    // —— TransferStateSelectable（R59）：官方状态转移（timeline/位置/速度/轨道全带） ——

    override fun exportTransferState(): PlayerTransferState? {
        // R62：空 timeline 的"成功转移"是 vacuous truth——接收端什么都不播且不再回退
        // 断点重投；无内容时返回 null 让调用方走 fallback
        if (castPlayer.mediaItemCount == 0) return null
        return PlayerTransferState.fromPlayer(castPlayer)
    }

    override fun importTransferState(state: PlayerTransferState): Boolean {
        // R63 B-6：契约要求"目标未就绪时返回 false，调用方回退断点重投路径"，
        // 而原实现**恒返回 true**。对照 Media3ControllerKernel 的 `val c = controller ?: return false`
        // ——那才是契约要的语义。本实现无任何就绪判定，于是：
        //   PlaybackSession.castToCurrentStream 已经 releaseKernel() 放掉本地内核
        //   → importTransferState 返回 true → fallback 分支被跳过
        //   → 接收端未就绪时：手机端内核已释放、接收端不播、无错误提示，
        //     只能靠"结束投屏会话"触发 exitCast 自救。
        // javap 实测 media3 1.11.0 CastPlayer 提供 isCastSessionAvailable()（委托
        // RemoteCastPlayer），用它判"目标未就绪"。
        if (!castPlayer.isCastSessionAvailable) return false
        // 空 timeline 同理不可"转移成功"：mediaItems 为空时接收端无从播放
        if (state.mediaItems.isEmpty()) return false
        state.setToPlayer(castPlayer)
        // setToPlayer 只恢复状态不触发加载；playWhenReady 已随状态恢复，prepare 即按语义起播
        castPlayer.prepare()
        startPolling() // R62：转移路径不走 prepare()，不补轮询则进度条冻结/AB 失效/断点不落盘（R54 同果）
        return true
    }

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
            listener?.onProgressChanged(currentPositionMs, bufferedPercentage)
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 500L
    }
}
