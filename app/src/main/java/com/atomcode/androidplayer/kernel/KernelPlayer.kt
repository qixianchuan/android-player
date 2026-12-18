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
     * 准备播放指定媒体源。
     *
     * ## 起播语义三内核不一致（2026-10-13 R66 纠偏）
     * - Media3：`doPrepare(..., playWhenReady = true)` 内部自带 `c.play()`——prepare 即起播；
     * - Cast：`prepare()` 末尾直接 `castPlayer.play()`——同上；
     * - ijk：`doPrepare` 只 `prepareAsync()`，等随后的 [play] 才起播（`pendingPlayWhenReady`
     *   兜住"稍后不要自动起播"）。
     *
     * R65 走查 K-4 曾在此写「**不得自动起播**」并把 Media3 的自动起播记为"历史行为"，
     * 但那是**契约文本与实现矛盾**：两个内核根本不受这条约束。当前不可观测，因为
     * 全仓 3 个调用点里 2 个是 prepare+play 成对，第 3 个（`castToCurrentStream` 的
     * fallback 分支，只 prepare 不 play）拿到的恒为 CastKernel，恰好也自带 play()。
     * 属「同族路径漏网」第四例——前三个都在代码路径上，这个漏在契约文本上。
     *
     * **不要把本文档读成"prepare 后必须补 play"**：ijk 已满足，另两个自己起了；
     * 反过来"prepare 后不调 play 就不会播"也不成立。若要统一（如支持"预加载但不播"），
     * 应先在接口上显式区分 prepare 与 preload，而不是依赖调用方记得补 play()。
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
    /** R74：展示标题（本地库来源为 DISPLAY_NAME）；null 时由 MediaTitleResolver 按 mediaId 解析 */
    val title: String? = null,
)
