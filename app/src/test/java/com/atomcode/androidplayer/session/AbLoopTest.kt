package com.atomcode.androidplayer.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R63 C-6：A-B 循环状态不变量的回归网。
 *
 * 承重用例是 [零长区间不触发跳转] 与 [反向区间不触发跳转]——播放被钉死这个症状
 * （每 500ms `seekTo(a)`）正是这两条造成的，且此前**零测试覆盖**。
 */
class AbLoopTest {

    // ---------- shouldRemainEnabled（改点后的合法化） ----------

    @Test
    fun `valid interval stays enabled`() {
        assertTrue(AbLoop.shouldRemainEnabled(enabled = true, aMs = 10_000, bMs = 20_000))
    }

    @Test
    fun `reversed interval must disable`() {
        // R63 C-6 的核心：开启循环后把 A 拖到 B 之后 → 必须自动关闭
        assertFalse(AbLoop.shouldRemainEnabled(enabled = true, aMs = 100_000, bMs = 20_000))
    }

    @Test
    fun `zero length interval must disable`() {
        // 零长最危险：positionMs >= b && positionMs >= a 恒真 → 每 500ms 触发一次
        assertFalse(AbLoop.shouldRemainEnabled(enabled = true, aMs = 20_000, bMs = 20_000))
    }

    @Test
    fun `incomplete interval must disable`() {
        assertFalse(AbLoop.shouldRemainEnabled(enabled = true, aMs = null, bMs = 20_000))
        assertFalse(AbLoop.shouldRemainEnabled(enabled = true, aMs = 10_000, bMs = null))
        assertFalse(AbLoop.shouldRemainEnabled(enabled = true, aMs = null, bMs = null))
    }

    @Test
    fun `already disabled stays disabled`() {
        assertFalse(AbLoop.shouldRemainEnabled(enabled = false, aMs = 10_000, bMs = 20_000))
    }

    // ---------- shouldTriggerSeek（进度回调判定） ----------

    @Test
    fun `triggers at and after B when interval valid`() {
        assertTrue(AbLoop.shouldTriggerSeek(true, 10_000, 20_000, 20_000))
        assertTrue(AbLoop.shouldTriggerSeek(true, 10_000, 20_000, 25_000))
    }

    @Test
    fun `does not trigger before B`() {
        assertFalse(AbLoop.shouldTriggerSeek(true, 10_000, 20_000, 19_999))
    }

    @Test
    fun `zero length interval does not trigger seek - playback pin guard`() {
        // a == b：positionMs >= b 恒真，若无 a<b 兜底则每 500ms seekTo(a) —— 播放钉死
        assertFalse(AbLoop.shouldTriggerSeek(true, 20_000, 20_000, 999_999))
    }

    @Test
    fun `reversed interval does not trigger seek - playback pin guard`() {
        // a > b：同样恒真，是 C-6 报告里"拖到 100s 再设 A"的实际形态
        assertFalse(AbLoop.shouldTriggerSeek(true, 100_000, 20_000, 100_000))
    }

    @Test
    fun `does not trigger when disabled or incomplete`() {
        assertFalse(AbLoop.shouldTriggerSeek(false, 10_000, 20_000, 30_000))
        assertFalse(AbLoop.shouldTriggerSeek(true, null, 20_000, 30_000))
        assertFalse(AbLoop.shouldTriggerSeek(true, 10_000, null, 30_000))
    }
}
