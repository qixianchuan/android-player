package com.atomcode.androidplayer.kernel

import android.content.Context
import android.util.Log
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
            // R63 B-9：改走 emitState，不再绕过 Media3EventBridge.stateOf 直发状态。
            // 原实现直发 PLAYING，而同一个文件的 emitState 注释恰恰宣称"映射必须与
            // media3 内核同源"——这条自造路径同时造成与 onPlaybackStateChanged(READY)
            // 的**重复**派发（投屏起播时 UI 收到两次 PLAYING，而 MainActivity 每次
            // onSessionStateChanged 都会跑 pipController.update）。
            // 回调签名没有 playbackState 参数，用 castPlayer.playbackState 读当前值。
            emitState(castPlayer.playbackState)
        }

        // R62：投屏连播换项必须派发——会话层的 currentMediaId/旧项断点落盘/AB 重置
        // 只由 onMediaItemChanged 驱动，不接则进度全记到首项 mediaId 上（断点错乱）
        //
        // R63 V-09 代码侧断言（原本要真 Chromecast 才能验的可达性，这里先钉住越界语义）：
        // `castPlayer.currentMediaItemIndex` 在 Cast 接收端会话被重置 / 队列清空后会返回
        // 越界值甚至负数，而它紧接着被当成 `mediaId` 写进 `PlaybackPositionStore.safeKey()`
        // —— 一旦越界，就会**把断点写到不存在的 mediaId 上**，等这个下标重新对应到别的视频时
        // 读出错的断点（错乱且难复现，因为错的那一次早就过去了）。
        // 与 V-06 的越界修复同源（那里加的是 `mediaItemCount == 0` 守卫）。
        //
        // 这里不吞异常而是**夹到合法区间**再派发：越界说明 Cast 端状态已不可信，
        // 此时任何 index 都是错的，派发 -1 让会话层走"清断点"语义，好过派发一个错下标。
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val raw = castPlayer.currentMediaItemIndex
            val count = castPlayer.mediaItemCount
            val safe = if (count > 0 && raw in 0 until count) raw else -1
            if (safe != raw) {
                // 留痕：V-09 靠真机确认这条分支是否真被触发过；触发即说明 Cast 越界路径真实可达
                Log.w(TAG, "V-09: onMediaItemTransition index 越界 raw=$raw count=$count -> 派发 -1")
            }
            listener?.onMediaItemChanged(safe)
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
        // R63 B-9：补 PREPARING。CastKernel 走 prepare() 时原本不发 PREPARING，
        // 而 Media3ControllerKernel.doPrepare 与 IjkPlayerKernel.doPrepare 都显式发。
        // 同一个 KernelState.PREPARING 三家有两家有一家没有，UI 侧对"准备中"的表现不一致。
        if (playbackState == Player.STATE_IDLE && !prepared) {
            dispatchState(KernelState.PREPARING)
            return
        }
        val mapped = Media3EventBridge.stateOf(playbackState, castPlayer.playWhenReady)
        // 2026-10-13 走查 K-3：ENDED 停轮询的**恢复路径**（与 Media3ControllerKernel.setState
        // 同源，判据收口 PollingPolicy）。CastKernel 原先只停不恢复——投屏播完后
        // seek/重播会让 CastPlayer 回到 BUFFERING/READY/PLAYING，但轮询不重启，
        // 进度条/AB/断点在重播段落全部静默冻结。
        if (PollingPolicy.shouldRestartAfterEnded(lastEmittedState, mapped)) startPolling()
        dispatchState(mapped)
        // R63 B-12：ENDED 后停轮询（IjkPlayerKernel 早就这么做，media3/cast 不停）。
        // 播完后 500ms Handler 循环继续对已完成的播放器取进度，是纯浪费。
        // 注：断点不受影响——ENDED 时 position == duration，PlaybackPositionStore 的
        // >95% 规则本就兜住；这是内核层的正确性问题，不是数据安全问题。
        if (mapped == KernelState.ENDED) stopPolling()
    }

    /**
     * 状态派发收口（2026-11-08 R67）：**同状态去重**。
     *
     * 三家内核此前不对称——Media3ControllerKernel.setState 首行就是
     * `if (newState == currentState) return`，而 CastKernel 每次回调都无条件派发，
     * ijk 的 `state` setter 同样不判重。Cast 侧后果最直接：`prepare()` 走
     * setMediaItem → prepare → play，这条链上 CastPlayer 会连发多个状态回调，
     * 最后一个非 IDLE 状态与末尾那句显式 PREPARING 撞在一起时会派发两次相同状态。
     * R63 B-9 修的正是这一类（"投屏起播时 UI 收到两次 PLAYING"），当时只把
     * onIsPlayingChanged 改走 emitState，**没有加去重**，所以同族问题仍然可达。
     *
     * 去重安全：全部消费方（PlaybackSession.onStateChanged → host.onSessionStateChanged
     * → PiP 参数刷新 / 播放键图标）都是幂等的，重复派发没有信息量，只会放大副作用。
     * 注意 [lastEmittedState] 同时是 K-3 的 ENDED 恢复判据的 previous，所以必须在
     * 这里维护——只在此处更新可保证"派发过的状态"与"判据看到的历史"同源。
     */
    private fun dispatchState(state: KernelState) {
        if (!StateDispatchPolicy.shouldDispatch(lastEmittedState, state)) return
        lastEmittedState = state
        listener?.onStateChanged(state)
    }

    /** 2026-10-13 走查 K-3：上一次派发出去的状态（ENDED 恢复判据的 previous） */
    private var lastEmittedState: KernelState = KernelState.IDLE

    /** R63 B-9：是否已 prepare 过（用于区分"还没开始的 IDLE"与"播完的 IDLE"） */
    private var prepared = false

    // —— KernelPlayer：生命周期 ——

    override fun prepare(source: KernelMediaSource) {
        // 2026-11-08 R67：`prepared` 必须**先**置位，再动 CastPlayer。
        // R63 B-9 的注释原文就写着"若不**先**置 prepared 标志，随后的 STATE_IDLE 回调会被
        // emitState 当成'还在准备'"，但实现把赋值放在了 setMediaItem/prepare/play **之后** ——
        // 即守卫在它自称要覆盖的那个窗口（play 调用期间）内根本没生效，属"注释与实现矛盾"
        // 的同族（R66 第四例漏在契约文本，本条漏在同一个方法内）。
        // 移到最前面后：窗口内 prepared==true → emitState(STATE_IDLE) 走正常映射而非
        // 补 PREPARING；末尾那句显式 dispatchState(PREPARING) 才是 PREPARING 的来源
        // （与 Media3ControllerKernel.doPrepare / IjkPlayerKernel.doPrepare 的"一次显式派发"对齐）。
        prepared = true
        // 记录进链前的状态：若 setMediaItem/prepare/play 期间 CastPlayer 已经把状态推出去
        // （典型是 IDLE → PREPARING，也可能直接跳到 PLAYING），末尾就不能再补一次 PREPARING。
        // 去重层只挡"连续相同状态"，**挡不住倒退**，所以这里必须显式判一次。
        val stateBeforeChain = lastEmittedState
        val item = MediaItem.fromUri(source.uri)
        if (source.startPositionMs > 0L) {
            castPlayer.setMediaItem(item, source.startPositionMs)
        } else {
            castPlayer.setMediaItem(item)
        }
        castPlayer.prepare()
        castPlayer.play()
        startPolling() // R54
        // 链上回调一次都没派发（CastPlayer 在会话/接收端未就绪等场景下确实可能静默）→
        // 由这里补上 PREPARING，与 Media3ControllerKernel.doPrepare 的显式 setState(PREPARING) 对齐。
        // 判据收口 StateDispatchPolicy.shouldSupplementPreparing（含"为什么不能只靠去重"的论证）。
        if (StateDispatchPolicy.shouldSupplementPreparing(stateBeforeChain, lastEmittedState)) {
            dispatchState(KernelState.PREPARING)
        }
    }

    override fun release() {
        // R63 B-8：补幂等门卫，与另两内核对齐。原先二次调用会对已 release 的
        // CastPlayer 再调一次 release()——当前会话层 release 后即置 null 所以不可达，
        // 但作为可选扩展接口的实现，任何持有引用的未来调用方都会踩。
        if (released) return
        released = true
        stopPolling() // R54；R63 B-12：ENDED 也会停，见 onStateChanged
        castPlayer.removeListener(playerListener)
        castPlayer.release()
        listener = null
    }

    /** R63 B-8：释放幂等标志 */
    private var released = false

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
        prepared = true // R63 B-9：同 prepare()，转移路径也要标已 prepare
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
        const val TAG = "CastKernel"
    }
}
