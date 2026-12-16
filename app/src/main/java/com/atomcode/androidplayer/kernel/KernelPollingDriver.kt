package com.atomcode.androidplayer.kernel

import android.os.Handler
import android.os.Looper

/**
 * 进度轮询驱动器（R71，架构提升第 3 步）：三家内核共用的 500ms 主线程轮询骨架。
 *
 * ## 背景
 * Media3ControllerKernel / IjkPlayerKernel / CastKernel 各自维护了一份几乎逐行相同的
 * 轮询骨架（`mainHandler` + `polling` 标志 + `Runnable` 自续排 + `startPolling/stopPolling`），
 * 唯一差异是**首 tick 时机**：
 * - Media3：`handler.post(runnable)` —— **立即**先 tick 一次，随后每 500ms 一次；
 * - ijk / Cast：`handler.postDelayed(runnable, 500)` —— **等一个间隔**再首次 tick。
 *
 * 三份复制品还带来过真实缺陷（R63 B-12 只给部分内核加了 ENDED 停轮询、K-3 又只停不恢复，
 * 见 [PollingPolicy] 注释）——调度骨架本身不应有三份。本类用组合（而非内核基类）收口：
 * 内核之间的状态机/渲染/队列/错误语义差异太大，不强行共用继承树，只共享这段纯调度。
 *
 * ## 语义契约（与抽离前逐条对齐）
 * - 所有方法在主线程调用（三家调用点本来全在主线程；[Scheduler] 默认落到主 Looper Handler）；
 * - [start] **幂等**：已在跑时不重复排；`immediate=true` 对应 Media3 口径（立即首 tick），
 *   默认 `false` 对应 ijk/Cast 口径（延迟一个间隔）；
 * - 每次 tick 回调 [onTick] 后自动续排下一次；若 [onTick] 内调了 [stop]，不再续排；
 * - [stop] **幂等**：置停并撤销尚未执行的 tick；已出队但已失效的 Runnable 执行时直接早退。
 *
 * 何时启停仍由各内核 + [PollingPolicy] 决定：本类只管"按间隔叫醒"，不含任何业务判据。
 */
internal class KernelPollingDriver(
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val scheduler: Scheduler = HandlerScheduler(),
    private val onTick: () -> Unit,
) {

    /** 调度器抽象：默认走主线程 Handler；测试注入假实现以便确定性验证状态机（无需 Robolectric） */
    internal interface Scheduler {
        fun post(runnable: Runnable)
        fun postDelayed(runnable: Runnable, delayMs: Long)
        fun remove(runnable: Runnable)
    }

    private class HandlerScheduler : Scheduler {
        private val handler = Handler(Looper.getMainLooper())
        override fun post(runnable: Runnable) {
            handler.post(runnable)
        }

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            handler.postDelayed(runnable, delayMs)
        }

        override fun remove(runnable: Runnable) {
            handler.removeCallbacks(runnable)
        }
    }

    private var running = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            onTick()
            // onTick 内可能触发 stop()（例如进度回调驱动会话收尾）：此时不再续排，
            // 避免旧三份实现那样多挂一次 500ms 后空跑的 Runnable
            if (!running) return
            scheduler.postDelayed(this, intervalMs)
        }
    }

    /**
     * 启动轮询（幂等）。
     *
     * @param immediate true = 立即先 tick 一次再按间隔续排（Media3 口径）；
     *                  false = 延迟一个 [intervalMs] 后再首次 tick（ijk / Cast 口径）
     */
    fun start(immediate: Boolean = false) {
        if (running) return
        running = true
        if (immediate) {
            scheduler.post(tickRunnable)
        } else {
            scheduler.postDelayed(tickRunnable, intervalMs)
        }
    }

    /** 停止轮询（幂等）：撤销尚未执行的 tick，之后即使旧 Runnable 被触发也直接早退 */
    fun stop() {
        running = false
        scheduler.remove(tickRunnable)
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 500L
    }
}