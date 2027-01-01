package com.atomcode.androidplayer.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R63：换内核/换源落盘决策的回归网。
 *
 * 这组用例守护的是 R63 的三个 P0 与两个 P1 的共同不变量——
 * **"读不到有效位置"绝不能被翻译成"清掉用户已有的断点"**。
 * 该不变量此前只写在 PlaybackSession 的注释里（`:242` "pos>0 才落盘…绝不该据此删掉
 * 旧项此前保存的断点"），**没有任何测试守护它**，所以 R62 的 saveProgressNow 绕过这道闸
 * （C-5）时全绿。
 *
 * 纯 JUnit，无 Android 依赖（沿用 R33 方法论）。
 */
class SessionPersistenceTest {

    // ---------- choosePersistPosition ----------

    @Test
    fun `live position wins over buffer when both usable`() {
        val r = SessionPersistence.choosePersistPosition(
            livePosMs = 30_000, liveDurationMs = 120_000,
            bufferedPosMs = 10_000, bufferedDurationMs = 120_000,
        )
        assertEquals(30_000L to 120_000L, r)
    }

    @Test
    fun `falls back to buffer when live position not yet available`() {
        // 换内核瞬间：新内核已建但尚未 prepare 成功，读数是 0
        val r = SessionPersistence.choosePersistPosition(
            livePosMs = 0, liveDurationMs = 0,
            bufferedPosMs = 45_000, bufferedDurationMs = 180_000,
        )
        assertEquals(45_000L to 180_000L, r)
    }

    @Test
    fun `falls back to buffer when live duration unknown but position nonzero`() {
        // C-5 的窗口：内核已连上、尚未 seek 到 startPos —— pos=0 而 dur>0，或反之。
        // 两种"半可用"都必须退化到缓冲，不能拿半可用读数去写。
        val r = SessionPersistence.choosePersistPosition(
            livePosMs = 0, liveDurationMs = 120_000,
            bufferedPosMs = 45_000, bufferedDurationMs = 180_000,
        )
        assertEquals(45_000L to 180_000L, r)

        val r2 = SessionPersistence.choosePersistPosition(
            livePosMs = 45_000, liveDurationMs = 0,
            bufferedPosMs = 10_000, bufferedDurationMs = 180_000,
        )
        assertEquals(10_000L to 180_000L, r2)
    }

    @Test
    fun `returns null when nothing usable - caller must NOT touch store`() {
        // **本组最承重的用例**：PlaybackPositionStore.save 对 pos<=0 是**删除**语义，
        // 所以返回 null（不写）才是不误删用户断点的唯一正确行为。
        assertNull(
            SessionPersistence.choosePersistPosition(
                livePosMs = 0, liveDurationMs = 0,
                bufferedPosMs = 0, bufferedDurationMs = 0,
            )
        )
    }

    @Test
    fun `returns null when live is usable but buffer is absent`() {
        // 缓冲缺失不应影响活体读数
        val r = SessionPersistence.choosePersistPosition(
            livePosMs = 1_000, liveDurationMs = 60_000,
            bufferedPosMs = 0, bufferedDurationMs = 0,
        )
        assertEquals(1_000L to 60_000L, r)
    }

    @Test
    fun `negative live position is treated as unusable`() {
        // ijk 的 getDuration() 未就绪时可能返回 -1（B-10），负数一律不可用
        val r = SessionPersistence.choosePersistPosition(
            livePosMs = -1, liveDurationMs = -1,
            bufferedPosMs = 5_000, bufferedDurationMs = 60_000,
        )
        assertEquals(5_000L to 60_000L, r)
        assertNull(
            SessionPersistence.choosePersistPosition(-1, -1, 0, 0)
        )
    }

    // ---------- R81：活体陈旧 → 改信缓冲（R64 挂账 2） ----------

    @Test
    fun `stale live reading falls back to buffer - R64 measured numbers`() {
        // R64 挂账 2 的原始数字：播放 19.8s 后按 HOME，onStop 的活体读数停在起播瞬间
        // 170ms，而 500ms 轮询缓冲里是 19.8s。旧规则"活体永远优先"落 170ms —— 断点被
        // 打回开头。此处断言落盘值必须是缓冲的 19.8s，且来源标记为 BUFFERED
        //（调用方据此**不出队**缓冲样本，onStop 第二次落盘才能落到同一个值）。
        val r = SessionPersistence.resolvePersistPosition(
            livePosMs = 170, liveDurationMs = 21_000,
            bufferedPosMs = 19_800, bufferedDurationMs = 21_000,
        )
        assertEquals(19_800L to 21_000L, r?.let { it.positionMs to it.durationMs })
        assertEquals(SessionPersistence.PersistSource.BUFFERED, r?.source)
        // 对外等价入口（choosePersistPosition）同样返回缓冲读数
        assertEquals(
            19_800L to 21_000L,
            SessionPersistence.choosePersistPosition(170, 21_000, 19_800, 21_000),
        )
    }

    @Test
    fun `stale tolerance is exactly two polling periods - three boundary points`() {
        // 容差 = 2 × 轮询默认间隔 = 1000ms，判据是**严格大于**：
        // 落后 999ms / 1000ms 仍算新鲜（信活体），落后 1001ms 才算陈旧（信缓冲）。
        val tol = SessionPersistence.LIVE_STALENESS_TOLERANCE_MS
        assertEquals(1_000L, tol)
        assertFalse("999ms 落后仍在容差内", SessionPersistence.isLivePositionStale(9_000, 9_999))
        assertFalse("1000ms 落后恰在边界上（不陈旧）", SessionPersistence.isLivePositionStale(9_000, 10_000))
        assertTrue("1001ms 落后超出容差（陈旧）", SessionPersistence.isLivePositionStale(9_000, 10_001))
        // 判据落到决策上：边界内信活体，越过边界信缓冲
        assertEquals(
            SessionPersistence.PersistSource.LIVE,
            SessionPersistence.resolvePersistPosition(9_000, 60_000, 10_000, 60_000)?.source,
        )
        assertEquals(
            SessionPersistence.PersistSource.BUFFERED,
            SessionPersistence.resolvePersistPosition(9_000, 60_000, 10_001, 60_000)?.source,
        )
    }

    // ---------- shouldPeriodicPersist ----------

    @Test
    fun `first tick does not persist because clock starts at zero`() {
        // 守护的是"时钟接近零"的边界行为（now - last < interval 时不写）。
        // 注意与生产行为的区别（2026-10-13 走查 T-1 纠正原注释）：生产首 tick 时
        // lastPersistedAtMs=0 而 elapsedRealtime() 是开机至今（通常远大于 10s），
        // 因此**会**提前落盘一次——无害（早写更安全），之后才按 10s 节流。
        assertFalse(
            SessionPersistence.shouldPeriodicPersist(
                nowMs = 1_000, lastPersistedAtMs = 0, lastPersistedPosMs = -1, currentPosMs = 5_000,
            )
        )
    }

    @Test
    fun `persists after interval elapsed and position advanced`() {
        assertTrue(
            SessionPersistence.shouldPeriodicPersist(
                nowMs = 15_000, lastPersistedAtMs = 0, lastPersistedPosMs = 5_000, currentPosMs = 20_000,
            )
        )
    }

    @Test
    fun `does not persist before interval elapsed`() {
        assertFalse(
            SessionPersistence.shouldPeriodicPersist(
                nowMs = 9_999, lastPersistedAtMs = 0, lastPersistedPosMs = 5_000, currentPosMs = 20_000,
            )
        )
    }

    @Test
    fun `does not persist when position unchanged even after interval`() {
        // 暂停态：每 500ms 一次回调但位置不动，重复写 SharedPreferences 毫无意义
        assertFalse(
            SessionPersistence.shouldPeriodicPersist(
                nowMs = 60_000, lastPersistedAtMs = 0, lastPersistedPosMs = 20_000, currentPosMs = 20_000,
            )
        )
    }

    @Test
    fun `does not persist non positive position`() {
        // 换源瞬间的 0 不能触发落盘（配合 choosePersistPosition 返回 null，整条链安全）
        assertFalse(
            SessionPersistence.shouldPeriodicPersist(
                nowMs = 60_000, lastPersistedAtMs = 0, lastPersistedPosMs = -1, currentPosMs = 0,
            )
        )
    }

    @Test
    fun `honours custom interval`() {
        assertTrue(
            SessionPersistence.shouldPeriodicPersist(
                nowMs = 3_000, lastPersistedAtMs = 0, lastPersistedPosMs = 1_000, currentPosMs = 2_000,
                intervalMs = 2_000,
            )
        )
        assertFalse(
            SessionPersistence.shouldPeriodicPersist(
                nowMs = 1_999, lastPersistedAtMs = 0, lastPersistedPosMs = 1_000, currentPosMs = 2_000,
                intervalMs = 2_000,
            )
        )
    }

    // ---------- isSourceChange ----------

    @Test
    fun `source change detected only when both present and different`() {
        assertTrue(SessionPersistence.isSourceChange("a", "b"))
        assertFalse(SessionPersistence.isSourceChange("a", "a"))
        assertFalse(SessionPersistence.isSourceChange(null, "b"))
        assertFalse(SessionPersistence.isSourceChange("a", null))
        assertFalse(SessionPersistence.isSourceChange(null, null))
    }
}
