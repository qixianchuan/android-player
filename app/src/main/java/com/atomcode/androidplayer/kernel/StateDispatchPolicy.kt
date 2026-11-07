package com.atomcode.androidplayer.kernel

/**
 * 内核状态派发的去重与补发判据（2026-11-08 R67 走查，纯函数，纳入测试网）。
 *
 * ## 背景：三家内核的派发语义此前不对称
 * - [Media3ControllerKernel.setState] 首行即 `if (newState == currentState) return`——自带去重；
 * - [CastKernel] 每收到一个 CastPlayer 回调就无条件派发，无去重；
 * - [IjkPlayerKernel] 的 `state` setter 同样不判重。
 *
 * Cast 侧后果最直接：`prepare()` 走 setMediaItem → prepare → play，链上 CastPlayer 会
 * 连发多个状态回调，而 R63 B-9 又在末尾补了一次显式 PREPARING。两个方向都会出问题：
 * 1. **重复派发**：同一状态连发两次（R63 B-9 记录的"投屏起播时 UI 收到两次 PLAYING"
 *    就是这一类）。全部消费方（PiP 参数刷新 / 播放键图标 / PlaybackSession 的历史清理）
 *    都幂等，重复没有信息量，只会放大副作用。
 * 2. **状态倒退**：链上已经推到 PLAYING/READY 之后，末尾再补一次 PREPARING，
 *    UI 会看到"播起来了又退回准备中"。**纯去重挡不住倒退**（两者状态不同），
 *    必须显式判一次——这正是 [shouldSupplementPreparing] 存在的理由。
 *
 * ## 为什么抽成纯函数
 * 沿用 R33/R63 方法论（抽纯函数 → 加测试 → 再拆结构）：这两条判据是"能变红"的部分，
 * 而 CastKernel 本身要 GMS + CastContext 才能构造，无法单测。抽出来后语义由用例锁死。
 */
object StateDispatchPolicy {

    /**
     * 该不该把这个状态派发出去：**与上一次派发出去的状态相同就丢弃**。
     *
     * @param lastEmitted 上一次**实际派发**出去的状态（不是"当前原生状态"）
     * @param next 本次待派发状态
     */
    fun shouldDispatch(lastEmitted: KernelState, next: KernelState): Boolean =
        lastEmitted != next

    /**
     * 起播链结束后，要不要补一次 PREPARING。
     *
     * @param stateBeforeChain 进入 setMediaItem/prepare/play **之前**最后一次派发的状态
     * @param stateAfterChain 链路结束后最后一次派发的状态
     * @return true = 链上一个状态都没派发出去（CastPlayer 在会话未就绪等场景下确实可能静默），
     *         此时由调用方补 PREPARING；false = 链上已派发过，末尾不得再补（会倒退或重复）
     *
     * 判据是"链前后是否变过"而不是"链后是不是 PREPARING"：
     * 链上若直接把状态推到 PLAYING（接收端极快时可达），末尾补 PREPARING 就是倒退；
     * 链上若派的恰好是 PREPARING，末尾再补就是重复。两种情况都该返回 false。
     */
    fun shouldSupplementPreparing(stateBeforeChain: KernelState, stateAfterChain: KernelState): Boolean =
        stateBeforeChain == stateAfterChain
}
