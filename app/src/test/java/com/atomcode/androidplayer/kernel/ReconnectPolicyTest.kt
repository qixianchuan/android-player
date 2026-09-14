package com.atomcode.androidplayer.kernel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R40 直播重连退避策略纯逻辑单测；R47 语义升级为显式直播标志（三分态）。
 * 契约：
 * - 未 prepared（liveConfirmed=false，时长未知）与点播（确认有时长）**一律不重连**——
 *   修复 r45 遗留 §2：点播起播失败被旧逻辑误判直播而静默重试；
 * - 确认直播按 1s→2s→4s→8s 指数退避，超 MAX_ATTEMPTS(4) 放弃。
 */
class ReconnectPolicyTest {

    @Test
    fun `unset state never reconnects`() {
        // R47 核心修复：prepared 前出错（时长未知）不静默重连，错误上抛 UI。
        // 注：policy 入参只有 liveConfirmed，故"确认点播"与"时长未知"在本层同表现（都 false），
        // 二者的区分在内核层（IjkPlayerKernel.liveConfirmed 由 onPrepared 的 duration 判定）。
        assertNull(ReconnectPolicy.nextDelay(0, liveConfirmed = false))
        assertNull(ReconnectPolicy.nextDelay(2, liveConfirmed = false))
    }

    @Test
    fun `negative attempt treated as first attempt`() {
        // R49 review：attempt 为负时不得让 shl 溢出成负数延迟（退避会失效）
        assertEquals(ReconnectPolicy.BASE_DELAY_MS, ReconnectPolicy.nextDelay(-1, liveConfirmed = true))
    }

    @Test
    fun `confirmed live backs off exponentially`() {
        assertEquals(1_000L, ReconnectPolicy.nextDelay(0, liveConfirmed = true))
        assertEquals(2_000L, ReconnectPolicy.nextDelay(1, liveConfirmed = true))
        assertEquals(4_000L, ReconnectPolicy.nextDelay(2, liveConfirmed = true))
    }

    @Test
    fun `delay capped at 8s on fourth attempt`() {
        assertEquals(8_000L, ReconnectPolicy.nextDelay(3, liveConfirmed = true))
    }

    @Test
    fun `gives up after max attempts`() {
        assertNull(ReconnectPolicy.nextDelay(ReconnectPolicy.MAX_ATTEMPTS, liveConfirmed = true))
        assertNull(ReconnectPolicy.nextDelay(ReconnectPolicy.MAX_ATTEMPTS + 5, liveConfirmed = true))
    }

    // —— R50：直播判定（isLiveStream），修"moov 后置容器 prepared 时读不到时长"的时序边界 ——

    @Test
    fun `unprepared source is never treated as live`() {
        // prepared 之前时长未知：即使读到 0/-1 也不得判直播（R47 核心语义不可回退）
        assertFalse(ReconnectPolicy.isLiveStream(preparedOnce = false, durationMs = 0L))
        assertFalse(ReconnectPolicy.isLiveStream(preparedOnce = false, durationMs = -1L))
    }

    @Test
    fun `prepared stream without duration counts as live`() {
        assertTrue(ReconnectPolicy.isLiveStream(preparedOnce = true, durationMs = 0L))
        assertTrue(ReconnectPolicy.isLiveStream(preparedOnce = true, durationMs = -1L))
    }

    @Test
    fun `prepared source with duration is vod even if snapshot read zero earlier`() {
        // moov 后置的 MP4：prepared 时刻时长未就绪（读到 0），错误发生时已就绪 → 重算纠正为非直播
        assertFalse(ReconnectPolicy.isLiveStream(preparedOnce = true, durationMs = 600_000L))
    }
}
