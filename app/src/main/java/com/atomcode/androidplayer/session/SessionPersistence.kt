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

    /**
     * 该次落盘到底采信了哪一路读数（R81：调用方据此决定要不要出队缓冲样本）。
     */
    enum class PersistSource { LIVE, BUFFERED }

    /** [resolvePersistPosition] 的结果：位置 + 时长 + 来源。 */
    data class PersistChoice(
        val positionMs: Long,
        val durationMs: Long,
        val source: PersistSource,
    )

    /**
     * 活体读数陈旧容差：**2 个内核轮询周期**。
     *
     * 缓冲样本由 [KernelPollingDriver] 的 500ms 轮询刷新（[PlaybackSession.onProgressChanged]），
     * 所以正常情况下活体读数与缓冲样本相差不超过 1 个周期；落后 2 个周期以上说明活体这一路
     * 读数已经过期（R64 挂账 2 实测：活体 170ms 而缓冲 19.8s）。常量从轮询默认间隔派生，
     * 改轮询粒度时这里自动跟随。
     */
    const val LIVE_STALENESS_TOLERANCE_MS = KernelPollingDriver.DEFAULT_INTERVAL_MS * 2

    /**
     * 活体读数是否**陈旧**：比最近一次轮询缓冲样本落后超过 [toleranceMs]。
     *
     * R81 抽出为公开函数的原因：判据此前隐含在"活体永远优先"的写法里，没有任何可复用的
     * 名字，也没有任何测试守护——于是 R64 实测到"onStop 落盘值停在起播瞬间（170ms）而同一
     * 内核的周期落盘是 19.8s"时，静态复核（R65）只能得出"路径无可见缺陷"。
     *
     * 只在两路都有正数读数时才可能陈旧（任一不可用属可用性问题，由
     * [resolvePersistPosition] 的分支处理）；容差用**严格大于**：恰好落后 2 个周期仍算新鲜。
     */
    fun isLivePositionStale(
        livePosMs: Long,
        bufferedPosMs: Long,
        toleranceMs: Long = LIVE_STALENESS_TOLERANCE_MS,
    ): Boolean = livePosMs > 0 && bufferedPosMs > 0 && bufferedPosMs - livePosMs > toleranceMs

    /**
     * 落盘位置决策：返回 `null` 表示**不该写**（调用方必须保持既有记录不动）。
     *
     * 优先级（R81 起）：**新鲜的活体读数 > 内存缓冲 > 陈旧的活体读数**。
     * - 活体可用（pos > 0 且 dur > 0）且不比缓冲陈旧时最准——它是刚被换掉的实例的真实读数；
     * - 活体不可用时（新内核刚建、尚未 prepare 成功，或切换瞬间读到 0）退化到
     *   [PlaybackSession] 的 `progressBuffer`；
     * - **活体可用但陈旧**（[isLivePositionStale]）时改信缓冲——R64 挂账 2 的修法：
     *   原实现"活体永远优先"，于是一旦活体这一路读到起播瞬间的快照（170ms），
     *   就会用过期读数盖掉缓冲里正在推进的 19.8s；
     * - 两者都不可用 → 返回 null。**这是本函数存在的主要理由**：
     *   [com.atomcode.androidplayer.playback.PlaybackPositionStore.save] 对
     *   `positionMs <= 0` 是**删除**语义，所以"没读到位置"绝不能被翻译成"清掉断点"。
     *   R63 C-5 之前 `saveProgressNow()` 没有这道闸，在内核已连上但尚未 seek 到
     *   startPos 的窗口内（dur > 0 而 pos == 0）会误删已有断点。
     */
    fun choosePersistPosition(
        livePosMs: Long,
        liveDurationMs: Long,
        bufferedPosMs: Long,
        bufferedDurationMs: Long,
    ): Pair<Long, Long>? =
        resolvePersistPosition(livePosMs, liveDurationMs, bufferedPosMs, bufferedDurationMs)
            ?.let { it.positionMs to it.durationMs }

    /**
     * 同 [choosePersistPosition] 的判据，但把**来源**也带出来（R81）。
     *
     * 调用方需要来源才能做对一件事：[PlaybackSession.persistCurrent] 落盘成功后要出队
     * 缓冲样本，但**只有活体被采信时才能出队**——onStop 是连续两次落盘
     * （`saveProgressNow` 一次 + 随后 `releaseKernel` 一次），若先判缓冲并把样本删掉，
     * 第二次落盘就拿不到它，只能退回那份陈旧的活体读数，落盘结果又被改回起播瞬间。
     */
    fun resolvePersistPosition(
        livePosMs: Long,
        liveDurationMs: Long,
        bufferedPosMs: Long,
        bufferedDurationMs: Long,
        staleToleranceMs: Long = LIVE_STALENESS_TOLERANCE_MS,
    ): PersistChoice? {
        val liveUsable = livePosMs > 0 && liveDurationMs > 0
        val bufferedUsable = bufferedPosMs > 0 && bufferedDurationMs > 0
        val liveStale = bufferedUsable &&
            isLivePositionStale(livePosMs, bufferedPosMs, staleToleranceMs)
        if (liveUsable && !liveStale) {
            return PersistChoice(livePosMs, liveDurationMs, PersistSource.LIVE)
        }
        if (bufferedUsable) {
            return PersistChoice(bufferedPosMs, bufferedDurationMs, PersistSource.BUFFERED)
        }
        return null
    }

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
