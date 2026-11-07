package com.atomcode.androidplayer.kernel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-11-08 R67 走查：内核状态派发去重/补发判据的回归网。
 *
 * 承重用例是 [preparing is not supplemented when the chain already advanced]——
 * 它守护的是"去重挡不住倒退"这条容易写错的判据：纯去重只看"是否相同"，
 * 而链上已推到 PLAYING 时末尾补 PREPARING 是**不同**状态，去重放行、UI 倒退。
 */
class StateDispatchPolicyTest {

    // ---------- shouldDispatch：同状态去重 ----------

    @Test
    fun `identical state is suppressed`() {
        // R63 B-9 记录的"投屏起播时 UI 收到两次 PLAYING"正是这一类
        assertFalse(StateDispatchPolicy.shouldDispatch(KernelState.PLAYING, KernelState.PLAYING))
        assertFalse(StateDispatchPolicy.shouldDispatch(KernelState.IDLE, KernelState.IDLE))
        assertFalse(StateDispatchPolicy.shouldDispatch(KernelState.ENDED, KernelState.ENDED))
    }

    @Test
    fun `any real transition is dispatched`() {
        assertTrue(StateDispatchPolicy.shouldDispatch(KernelState.IDLE, KernelState.PREPARING))
        assertTrue(StateDispatchPolicy.shouldDispatch(KernelState.BUFFERING, KernelState.READY))
        assertTrue(StateDispatchPolicy.shouldDispatch(KernelState.PLAYING, KernelState.PAUSED))
        assertTrue(StateDispatchPolicy.shouldDispatch(KernelState.PLAYING, KernelState.ENDED))
    }

    @Test
    fun `same-state suppression never hides a legal out-of-order sequence`() {
        // 真实状态机里相邻两次派发恒为不同状态，去重只吃掉"同一状态连发"
        val seq = listOf(
            KernelState.IDLE, KernelState.PREPARING, KernelState.BUFFERING,
            KernelState.READY, KernelState.PLAYING, KernelState.PAUSED,
            KernelState.PLAYING, KernelState.ENDED,
        )
        seq.zipWithNext().forEach { (a, b) ->
            assertTrue("$a -> $b 必须派发", StateDispatchPolicy.shouldDispatch(a, b))
        }
    }

    // ---------- shouldSupplementPreparing：起播链末尾补 PREPARING ----------

    @Test
    fun `preparing is supplemented when the chain dispatched nothing`() {
        // CastPlayer 在会话/接收端未就绪时可能全程静默 → 需要补一次（对齐另两内核）
        assertTrue(
            StateDispatchPolicy.shouldSupplementPreparing(KernelState.IDLE, KernelState.IDLE)
        )
        assertTrue(
            StateDispatchPolicy.shouldSupplementPreparing(KernelState.ENDED, KernelState.ENDED)
        )
    }

    @Test
    fun `preparing is not supplemented when the chain already dispatched preparing`() {
        // 链上已派出 PREPARING：再补一次就是**重复**
        assertFalse(
            StateDispatchPolicy.shouldSupplementPreparing(KernelState.IDLE, KernelState.PREPARING)
        )
    }

    @Test
    fun `preparing is not supplemented when the chain already advanced`() {
        // **本组最承重**：去重只看"是否相同"，挡不住倒退。
        // 接收端极快时链上可能直接从 IDLE 跳到 PLAYING/READY，末尾补 PREPARING 会让 UI
        // 看到"已经播起来了又退回准备中"。
        assertFalse(
            StateDispatchPolicy.shouldSupplementPreparing(KernelState.IDLE, KernelState.PLAYING)
        )
        assertFalse(
            StateDispatchPolicy.shouldSupplementPreparing(KernelState.IDLE, KernelState.READY)
        )
        assertFalse(
            StateDispatchPolicy.shouldSupplementPreparing(KernelState.IDLE, KernelState.BUFFERING)
        )
    }

    @Test
    fun `supplement never fires when the chain moved at all`() {
        // 判据是"链前后有没有变过"，与具体变成什么无关：
        // 只要变过就不补，避免与链上派发重复/倒退
        KernelState.entries
            .filter { it != KernelState.IDLE }
            .forEach { after ->
                assertFalse(
                    "IDLE -> $after 已变过，不应再补 PREPARING",
                    StateDispatchPolicy.shouldSupplementPreparing(KernelState.IDLE, after),
                )
            }
    }
}
