package com.atomcode.androidplayer.kernel

/**
 * 直播重连退避策略（R40 自候选池销账，纯函数可单测）。
 *
 * 场景：ijk 内核播放直播流（duration<=0）时网络抖动会直接回调 onError，
 * 无 Media3 的 LiveConfiguration 自愈能力，需自行重连。
 *
 * 规则：
 * - 仅直播流（durationMs<=0）重连；点播失败直接上抛给 UI 层（用户可手动重试）
 * - 指数退避：1s → 2s → 4s，封顶 8s；超过最大尝试次数放弃
 * - 成功起播（prepared）后尝试数归零
 */
object ReconnectPolicy {

    const val MAX_ATTEMPTS = 3
    const val BASE_DELAY_MS = 1_000L
    const val MAX_DELAY_MS = 8_000L

    /** 重连决策：null = 放弃（非直播 / 超次数）；否则返回延迟毫秒 */
    fun nextDelay(attempt: Int, durationMs: Long): Long? {
        if (durationMs > 0L) return null // 点播不重连
        if (attempt >= MAX_ATTEMPTS) return null
        val delay = BASE_DELAY_MS shl attempt.coerceAtMost(3) // 1s,2s,4s(,8s)
        return delay.coerceAtMost(MAX_DELAY_MS)
    }
}
