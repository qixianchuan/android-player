package com.atomcode.androidplayer.session

/**
 * R63 C-6：A-B 循环的状态不变量与判定（纯逻辑，从 [PlaybackSession] 抽出，可直接单测）。
 *
 * ## 抽出来的原因
 * R62 之前 AB 三态是 [PlaybackSession] 上三个独立的 public `var`（`loopPointA` /
 * `loopPointB` / `loopEnabled`），UI 可以任意组合。而 `a < b` 这条不变量**只在
 * `toggleLoop()` 那一刻校验一次**——"开启循环"之后用户再打开工具面板改 A/B 点，
 * 没有任何路径重新校验，于是：
 *   设 A=10s、B=20s → 开启循环 → 拖到 100s → 再"设 A"=100s
 *   此时 a=100s > b=20s，而进度判据是 `positionMs >= b` 恒真
 *   → 每 500ms `seekTo(a)`，**播放被永久钉死在 100s**，
 *     用户唯一出路是手动"清除循环"。
 *
 * 与 R62 报告 §二 那个"同族路径漏网"是同一类问题的另一面：不是漏了某个调用点，
 * 而是**不变量只在一个入口被维护**。修法不是"再补一个校验"，而是把不变量收进
 * 状态的唯一写入口（setter），让任何改 A/B 点的路径都自动维持它。
 *
 * 纯逻辑，无 Android 依赖（沿用 R33 方法论）。
 */
object AbLoop {

    /**
     * 改 A/B 点之后的合法化：循环还能保持开启吗？
     *
     * 任一条件不成立即**必须关闭** `loopEnabled`：
     * - `a == null` / `b == null`：区间不完整
     * - `a >= b`：区间非法或为零长。零长尤其危险——`positionMs >= b && positionMs >= a`
     *   恒真，判定会每 500ms 触发一次 `seekTo(a)`，播放被钉死。
     */
    fun shouldRemainEnabled(enabled: Boolean, aMs: Long?, bMs: Long?): Boolean =
        enabled && aMs != null && bMs != null && aMs < bMs

    /**
     * 进度回调里的跳转判定。
     *
     * 多一道 `aMs < bMs` 兜底：即使有不变量漏网的路径（旧的 SharedPreferences /
     * 跨进程状态、或将来新增的写入口），非法区间也**不会**触发每 500ms 一次的 seek。
     * 轮询粒度 500ms，B 点最多越界半秒，预览场景可接受（沿用 R18 的取舍）。
     */
    fun shouldTriggerSeek(enabled: Boolean, aMs: Long?, bMs: Long?, positionMs: Long): Boolean =
        enabled && aMs != null && bMs != null && aMs < bMs && positionMs >= bMs
}
