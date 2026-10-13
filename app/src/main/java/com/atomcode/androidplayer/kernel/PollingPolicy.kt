package com.atomcode.androidplayer.kernel

/**
 * 进度轮询的启停判据（2026-10-13 全仓走查 K-3，纯函数，纳入测试网）。
 *
 * ## 背景：R63 B-12 的同族路径漏网
 * R63 B-12 给 Media3/Cast 两内核加上「ENDED 停轮询」（播完还 500ms 轮询一个已完成的
 * 播放器是纯浪费），但**只加了停、没加恢复**：
 * - [KernelPlayer] 契约下进度条/时间码的唯一数据源是内核轮询（`onProgressChanged`，
 *   UI 层只消费事件，见 PlayerControllerView 类注释）；
 * - `startPolling()` 的原调用点只有 prepare / setPlaylist / importTransferState
 *   ——没有任何状态迁移路径会重启轮询；
 * - ijk 内核对同一问题有显式处理：`play()` 的 ENDED 分支 seekTo(0)+start+startPolling、
 *   `seekTo()` 的 ENDED 分支 state=READY+startPolling（IjkPlayerKernel.kt，R62 修）。
 *
 * 后果（Media3 主内核，默认构建）：播完 → 点重播或拖进度条 → ExoPlayer 正常恢复播放
 * （ENDED → BUFFERING → READY → PLAYING），但轮询不重启 → 进度条/时间码冻结、
 * AB 循环失效、断点停更（重播段落进度丢失），直到切换源（prepare）才恢复。
 *
 * ## 判据
 * 仅当「从 ENDED 迁出到 native 可能正在运行的四个态」时重启：
 * - BUFFERING/READY/PLAYING/PAUSED：恢复路径（play()/seekTo() 触发）的目标态；
 * - 不含 PREPARING：换源路径由 doPrepare 直接 startPolling，无需本判据；
 * - 不含 IDLE：ENDED 后被 stop/释放走 IDLE，此时没有可轮询的活实例。
 */
object PollingPolicy {

    /** native 可能处于运行态的状态集合（与 IjkPlayerKernel.pause 的白名单同源） */
    private val RUNNING_STATES = setOf(
        KernelState.BUFFERING,
        KernelState.READY,
        KernelState.PLAYING,
        KernelState.PAUSED,
    )

    /**
     * 状态迁移是否应（重）启进度轮询。
     *
     * @param previous 迁移前状态（实现方须自行记录，见 Media3ControllerKernel.currentState）
     * @param next 迁移后状态
     * @return true = 调用方应调用 startPolling()（幂等，重复调用无副作用）
     */
    fun shouldRestartAfterEnded(previous: KernelState, next: KernelState): Boolean =
        previous == KernelState.ENDED && next in RUNNING_STATES
}
