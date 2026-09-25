package com.atomcode.androidplayer.kernel

/**
 * 直播重连退避策略（R40 自候选池销账，纯函数可单测）。
 *
 * 场景：ijk 内核播放直播流（duration<=0）时网络抖动会直接回调 onError，
 * 无 Media3 的 LiveConfiguration 自愈能力，需自行重连。
 *
 * R47 语义升级（修 r45 遗留 §2）：判定依据从"瞬时 duration<=0"改为"显式直播标志"
 * ——只有 prepared 后确认无时长的流才叫直播：
 * - **未 prepared（时长未知）出错：不重连**——点播起播失败会被旧逻辑误判为直播
 *   而静默无限重试，用户只见转圈不见错误；
 * - 确认点播（prepared 后有时长）：不重连，失败上抛给 UI；
 * - 确认直播：指数退避 1s→2s→4s（封顶 8s），超 MAX_ATTEMPTS 放弃。
 */
object ReconnectPolicy {

    const val MAX_ATTEMPTS = 4
    const val BASE_DELAY_MS = 1_000L
    const val MAX_DELAY_MS = 8_000L

    /**
     * 直播判定（R50 修正时序边界）：
     * - **prepared 之前**：时长未知，恒判非直播 → 点播起播失败不得被静默重连（R47 核心）；
     * - **prepared 之后**：用实时 duration 判定（>0 点播 / <=0 直播）。
     *
     * 为什么在 onError 时要**重算**而不是只用 onPrepared 的快照：部分容器（moov 后置的 MP4）
     * 在 prepared 时刻时长尚未就绪（读到 0），快照会把点播误判成直播；错误发生时若已能读到
     * 有效时长，重算即自动纠正为"非直播"，错误照常上抛 UI。
     */
    fun isLiveStream(preparedOnce: Boolean, durationMs: Long): Boolean =
        preparedOnce && durationMs <= 0L

    /**
     * R62：跨 prepared 的总重连预算封顶。
     *
     * 旧形态下 reconnectAttempt 每次 onPrepared 归零，对"能握手出 manifest、随即断流"的坏直播，
     * 每一轮都按 attempt=0 计算 → 恒定 1s 延迟、永不触达 MAX_ATTEMPTS，UI 永远停在 BUFFERING
     * 且错误永不上抛（R40 "超次数放弃"的设计意图被架空）。调用方另维一个不归零的
     * totalBudget，有效计数取两者较大值：连续失败照常推进退避；"短暂成功后又断"的循环
     * 累计到预算后同样放弃。GRACE 个周期内的 prepared 成功视为真实恢复，不占用有效计数。
     */
    fun effectiveAttempt(attempt: Int, totalBudget: Int, grace: Int = 2): Int =
        maxOf(attempt, (totalBudget - grace).coerceAtLeast(0))

    /** 重连决策：null = 放弃（非确认直播 / 超次数）；否则返回延迟毫秒 */
    fun nextDelay(attempt: Int, liveConfirmed: Boolean): Long? {
        if (!liveConfirmed) return null // 点播 / 时长未知：不上抛前先重连会吞错误
        if (attempt >= MAX_ATTEMPTS) return null
        // R49 review：attempt 钳到 0..3——负数移位在 Kotlin 里按 (n and 63) 取模，
        // shl -1 会变成 shl 63 溢出为负延迟（postDelayed 负数 = 立即重连、退避失效）
        val delay = BASE_DELAY_MS shl attempt.coerceIn(0, 3) // 1s,2s,4s(,8s)
        return delay.coerceAtMost(MAX_DELAY_MS)
    }
}
