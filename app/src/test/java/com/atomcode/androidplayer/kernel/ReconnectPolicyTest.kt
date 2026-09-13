package com.atomcode.androidplayer.kernel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        // R47 核心修复：prepared 前出错（时长未知）不静默重连，错误上抛 UI
        assertNull(ReconnectPolicy.nextDelay(0, liveConfirmed = false))
        assertNull(ReconnectPolicy.nextDelay(2, liveConfirmed = false))
    }

    @Test
    fun `vod never reconnects`() {
        assertNull(ReconnectPolicy.nextDelay(0, liveConfirmed = false))
        assertNull(ReconnectPolicy.nextDelay(2, liveConfirmed = false))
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
}
