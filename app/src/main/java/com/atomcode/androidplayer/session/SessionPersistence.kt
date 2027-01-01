package com.atomcode.androidplayer.session

import com.atomcode.androidplayer.kernel.KernelPollingDriver

/**
 * R63：换内核 / 换源时的落盘决策（纯逻辑，从 [PlaybackSession] 抽出，可直接单测）。
 *
 * 抽出来的原因：R62 的 B3/B5/B6 三处修复**各自在所在路径上都是对的**，
 * 但它们共同的根因「换内核前必落盘」只在最先被发现的那条路径上被修掉，
 * 同族路径（`playUrl` 入口、`exitCast` 出口）漏网——用户切源或退出投屏时断点整段蒸发。
 * 把决策做成纯函数 + 让 [PlaybackSession.releaseKernel] 无条件调用，
 * 是为了让"漏掉"从**纪律问题**变成**结构上不可能**。
 *
 * 纯逻辑，无 Android 依赖（沿用 R33「抽纯函数 → 加测试 → 再拆结构」的方法论）。
 */
object SessionPersistence {

    /** 周期落盘的最小间隔（ms）。取 10s：明显短于"用户切后台/划任务"的典型间隔，
     *  又短到 LMK 杀进程时最多丢 10s 而不是整段。 */
    const val PERIODIC_PERSIST_INTERVAL_MS = 10_000L

    /** 进度轮询周期（ms）：直接取三家内核共用的 [KernelPollingDriver.DEFAULT_INTERVAL_MS]，
     *  不复制字面量——改轮询粒度时容差要跟着走，而不是留一处漂移的口径。
     *  `progressBuffer` 里的样本最多比"此刻"旧一个周期。 */
    const val PROGRESS_POLL_INTERVAL_MS = KernelPollingDriver.DEFAULT_INTERVAL_MS

    /**
     * 活体读数被判"陈旧"的容差（ms）：两个轮询周期。
     *
     * 判据的物理含义：缓冲样本是**过去某次 tick 的读数**，活体读数是**此刻的读数**，
     * 正常播放中后者只会 ≥ 前者，最多因样本滞后一个周期而略小。所以活体比缓冲
     * **落后超过一个周期再加一个周期的抖动余量**，就说明它没跟着播放前进
     * （读数停在起播瞬间 / 来自旧实例快照），此时它不再可信。
     */
    const val LIVE_STALE_TOLERANCE_MS = PROGRESS_POLL_INTERVAL_MS * 2

    /**
     * 落盘位置决策：返回 `null` 表示**不该写**（调用方必须保持既有记录不动）。
     *
     * 优先级：**可信来源 > 另一个来源**，而不是"活体永远优先"。
     * - 两者都可用（pos > 0 且 dur > 0）时比一次读数：活体若比缓冲样本落后超过
     *   [LIVE_STALE_TOLERANCE_MS]，说明它没跟着播放前进（**R64 挂账 2**：播放 N 秒后
     *   按 HOME，onStop 读到的活体值停在起播瞬间 141/170/352ms，而同一内核的周期
     *   落盘读数是精准的 9.7s/19.8s——原判据"活体 > 0 就赢"于是把断点写成 170ms，
     *   等于每次退后台都把用户的整段进度清成"刚起播"）。此时改用缓冲样本；
     * - 活体可用而缓冲缺失 → 活体；
     * - 活体不可用（新内核刚建、尚未 prepare 成功，或切换瞬间读到 0 / ijk 的 -1）→ 缓冲；
     * - 两者都不可用 → 返回 null。**这是本函数存在的主要理由**：
     *   [com.atomcode.androidplayer.playback.PlaybackPositionStore.save] 对
     *   `positionMs <= 0` 是**删除**语义，所以"没读到位置"绝不能被翻译成"清掉断点"。
     *   R63 C-5 之前 `saveProgressNow()` 没有这道闸，在内核已连上但尚未 seek 到
     *   startPos 的窗口内（dur > 0 而 pos == 0）会误删已有断点。
     *
     * 已知取舍（不是缺陷，别当新问题再提）：用户**向后拖动超过 1s** 后、在下一次
     * 进度 tick（≤500ms）刷新缓冲之前就退后台时，活体会被误判陈旧、落盘成拖动前的
     * 位置。代价上限是"刚放弃的那段拖动"，远小于原判据的"整段进度清零"，且缓冲
     * 只由 tick 写入，无法在不侵入 seek 调用链的前提下消除该窗口。
     */
    fun choosePersistPosition(
        livePosMs: Long,
        liveDurationMs: Long,
        bufferedPosMs: Long,
        bufferedDurationMs: Long,
    ): Pair<Long, Long>? {
        val liveUsable = livePosMs > 0 && liveDurationMs > 0
        val bufferedUsable = bufferedPosMs > 0 && bufferedDurationMs > 0
        if (liveUsable && bufferedUsable) {
            // 活体落后于最近一次 tick 的读数 → 该读数不是在跟踪播放，改信缓冲
            return if (isLivePositionStale(livePosMs, bufferedPosMs)) {
                bufferedPosMs to bufferedDurationMs
            } else {
                livePosMs to liveDurationMs
            }
        }
        if (liveUsable) return livePosMs to liveDurationMs
        if (bufferedUsable) return bufferedPosMs to bufferedDurationMs
        return null
    }

    /**
     * 活体读数是否落后于最近一次轮询样本超过 [LIVE_STALE_TOLERANCE_MS]（= 没跟着播放前进）。
     *
     * 公开的理由不只是 [choosePersistPosition]：调用方还要据此决定**缓冲样本是否已被采信**。
     * [PlaybackSession.persistCurrent] 在缓冲被采信时必须保留该样本——onStop 是
     * `saveProgressNow()` + `releaseKernel()` 连续两次落盘，若第一次就把样本出队，
     * 第二次只剩那个陈旧活体读数，刚写对的断点会被自己覆盖回起播瞬间。
     */
    fun isLivePositionStale(livePosMs: Long, bufferedPosMs: Long): Boolean =
        bufferedPosMs - livePosMs > LIVE_STALE_TOLERANCE_MS

    /**
     * 周期落盘的节流决策：是否该在这次进度回调里顺手落盘。
     *
     * 场景（R63 E-03）：小窗 / Cast 存活期间 [PlaybackSession.onProgressChanged] 每 500ms
     * 触发，但 [com.atomcode.androidplayer.MainActivity.onStop] 因早退、onDestroy 只在
     * "划任务"时走 —— 于是整段进度只在内存里，进程被 LMK/OEM 回收（**不调 onDestroy**）
     * 就整段蒸发，且该条目因 `allHistory()` 过滤 `pos <= 0` 从历史列表里消失。
     *
     * 节流而非每次都写：每次都 `positionStore.save` 意味着每 500ms 一次 SharedPreferences
     * 落盘。返回值只回答"该不该写"，不回答"写什么"（写什么仍走 [choosePersistPosition]）。
     */
    fun shouldPeriodicPersist(
        nowMs: Long,
        lastPersistedAtMs: Long,
        lastPersistedPosMs: Long,
        currentPosMs: Long,
        intervalMs: Long = PERIODIC_PERSIST_INTERVAL_MS,
    ): Boolean {
        if (currentPosMs <= 0) return false
        if (currentPosMs == lastPersistedPosMs) return false // 暂停态：位置没变，重复写无意义
        return nowMs - lastPersistedAtMs >= intervalMs
    }

    /**
     * 换源判定：旧项是否与新起播项不同。
     *
     * 语义决定"要不要重置 AB 循环"——[PlaybackSession.onMediaItemChanged] 的 R57 守卫
     * （`source.uri != currentMediaId`）就是这条。同项重播时 AB 点仍绑定同一条时间轴，
     * 应当保留。
     *
     * **要求两侧都非空**：没有新源（`newMediaId == null`，如空队列 / 越界 startIndex）时
     * 不算换源——此时 A/B 点仍绑定着当前那一项的时间轴，保留才是对的。
     * （首版实现只判 `old != null && old != new`，被本方法的用例抓到
     *  `isSourceChange("a", null) == true`，已修正。）
     */
    fun isSourceChange(oldMediaId: String?, newMediaId: String?): Boolean =
        oldMediaId != null && newMediaId != null && oldMediaId != newMediaId
}
