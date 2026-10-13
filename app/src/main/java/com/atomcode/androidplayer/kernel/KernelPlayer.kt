package com.atomcode.androidplayer.kernel

/**
 * V0.3 内核抽象层（设计依据：docs/learning/06 内核抽象层设计草案）
 *
 * 策略："最小稳定核心 + 可选扩展接口"——本接口只包含两个内核（Media3/ijk）
 * 都能可靠且语义一致实现的原子操作；内核差异能力走可选扩展接口（TrackSelectable 等）。
 * 语义偏向 Media3 的 playWhenReady 模型（主内核），ijk 做适配层。
 */
interface KernelPlayer {

    // —— 生命周期 ——

    /**
     * 准备播放指定媒体源。**不得自动起播**——起播一律由随后的 [play] 驱动
     * （ijk 侧 prepare 后等 play()；Media3 侧现状是自动起播，属历史行为，
     * 2026-10-13 走查 K-4 记录：调用方 PlaybackSession 恒为 prepare+play 成对调用，
     * 行为一致，但契约以此处为准）。
     */
    fun prepare(source: KernelMediaSource)
    fun release()

    // —— 控制（playWhenReady 语义）——
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)
    fun setVolume(left: Float, right: Float)
    fun setLooping(loop: Boolean)

    // —— 查询 ——
    val isPlaying: Boolean
    val currentPositionMs: Long
    val durationMs: Long
    val bufferedPercentage: Int

    // —— 渲染（内核与渲染分离）——
    fun attachSurface(surface: Any?)

    // —— 事件 ——
    fun setListener(listener: KernelListener?)
}

/** 统一播放状态机（dkplayer 10 态的业务化精简，见 06 草案 §三） */
enum class KernelState {
    IDLE,
    PREPARING,
    BUFFERING,
    READY,
    PLAYING,
    PAUSED,
    ENDED,
}

/** 结构化错误（分类学抄自 iPlayer 的 IMediaPlayer 错误码体系，见 06 草案） */
data class KernelError(
    val category: Category,
    val code: Int?,
    val message: String?,
) {
    enum class Category { NETWORK, PROTOCOL, DECODE, UNSUPPORTED, UNKNOWN }
}

/** 事件回调：空默认方法（学 Media3 Listener），实现方按需覆写 */
interface KernelListener {
    fun onStateChanged(state: KernelState) {}
    fun onProgressChanged(positionMs: Long, bufferedPercentage: Int) {}
    fun onVideoSizeChanged(width: Int, height: Int, rotationDegrees: Int) {}
    fun onError(error: KernelError) {}

    /** 列表项切换（R11）：index 为新当前项；无队列/单队列时由实现方决定是否回调 */
    fun onMediaItemChanged(index: Int) {}
}

/** 轻量媒体源：V0.3 先支持网络/本地 Uri，asset 与 headers 后续按需扩展 */
data class KernelMediaSource(
    val uri: String,
    val mimeType: String? = null, // 网络流类型不明确时显式指定（如 HLS/DASH）
    /** 断点续播起始位置（毫秒，<=0 从头播），由 store 读出后传入（V0.4） */
    val startPositionMs: Long = 0L,
    /** 外挂字幕（V0.4 收尾，07 专题四）：可选一条 SRT/WebVTT 字幕轨 */
    val subtitleUri: String? = null,
    val subtitleMimeType: String? = null, // 如 MimeTypes.APPLICATION_SUBRIP
)
