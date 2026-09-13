package com.atomcode.androidplayer.kernel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * R40：直播重连退避策略纯逻辑单测。
 * 契约：点播不重连；直播按 1s→2s→4s→8s 指数退避封顶 8s；超 MAX_ATTEMPTS(4) 次放弃。
 */
class ReconnectPolicyTest {

    @Test
    fun `vod never reconnects`() {
        assertNull(ReconnectPolicy.nextDelay(0, 100_000L))
        assertNull(ReconnectPolicy.nextDelay(2, 60_000L))
    }

    @Test
    fun `live stream backs off exponentially`() {
        assertEquals(1_000L, ReconnectPolicy.nextDelay(0, 0L))
        assertEquals(2_000L, ReconnectPolicy.nextDelay(1, 0L))
        assertEquals(4_000L, ReconnectPolicy.nextDelay(2, 0L))
    }

    @Test
    fun `delay capped at 8s on fourth attempt`() {
        // attempt 0..3 → 1s/2s/4s/8s；封顶在最后一次尝试命中
        assertEquals(8_000L, ReconnectPolicy.nextDelay(3, 0L))
    }

    @Test
    fun `gives up after max attempts`() {
        assertNull(ReconnectPolicy.nextDelay(ReconnectPolicy.MAX_ATTEMPTS, 0L))
        assertNull(ReconnectPolicy.nextDelay(ReconnectPolicy.MAX_ATTEMPTS + 5, 0L))
    }

    @Test
    fun `negative duration counts as live`() {
        // durationMs<=0 均视为直播（ijk 对直播常报负 duration）
        assertEquals(1_000L, ReconnectPolicy.nextDelay(0, -1L))
    }
}
