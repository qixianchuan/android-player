package com.atomcode.androidplayer.kernel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-13 全仓走查 K-3：ENDED 停轮询后恢复路径的回归网。
 *
 * 承重用例是 [restarts when replaying after ended] 与
 * [restarts when seeking after ended]——"播完重播后进度条冻结"这个症状
 * （视频在播但 onProgressChanged 不再到达）正是没有这条恢复路径造成的。
 */
class PollingPolicyTest {

    // ---------- 恢复路径：必须重启 ----------

    @Test
    fun `restarts when replaying after ended`() {
        // 重播按钮：play() → ExoPlayer 自动重播 → onIsPlayingChanged → PLAYING
        assertTrue(PollingPolicy.shouldRestartAfterEnded(KernelState.ENDED, KernelState.PLAYING))
    }

    @Test
    fun `restarts when seeking after ended`() {
        // 拖进度条：seekTo → onPositionDiscontinuity + BUFFERING/READY
        assertTrue(PollingPolicy.shouldRestartAfterEnded(KernelState.ENDED, KernelState.BUFFERING))
        assertTrue(PollingPolicy.shouldRestartAfterEnded(KernelState.ENDED, KernelState.READY))
        assertTrue(PollingPolicy.shouldRestartAfterEnded(KernelState.ENDED, KernelState.PAUSED))
    }

    // ---------- 非恢复路径：不得重启 ----------

    @Test
    fun `does not restart from non-ended states`() {
        // 播放中的常规状态迁移由 doPrepare 的 startPolling 覆盖，不归本判据
        assertFalse(PollingPolicy.shouldRestartAfterEnded(KernelState.PLAYING, KernelState.PLAYING))
        assertFalse(PollingPolicy.shouldRestartAfterEnded(KernelState.BUFFERING, KernelState.PLAYING))
        assertFalse(PollingPolicy.shouldRestartAfterEnded(KernelState.PAUSED, KernelState.READY))
        assertFalse(PollingPolicy.shouldRestartAfterEnded(KernelState.IDLE, KernelState.PREPARING))
    }

    @Test
    fun `ended to idle does not restart - no live instance to poll`() {
        // ENDED 后被 stop/释放走 IDLE：没有活实例，重启只会空转
        assertFalse(PollingPolicy.shouldRestartAfterEnded(KernelState.ENDED, KernelState.IDLE))
    }

    @Test
    fun `ended to preparing does not restart - prepare path starts polling itself`() {
        // 换源走 doPrepare/doSetPlaylist，那里已显式 startPolling
        assertFalse(PollingPolicy.shouldRestartAfterEnded(KernelState.ENDED, KernelState.PREPARING))
    }

    @Test
    fun `ended to ended does not restart`() {
        assertFalse(PollingPolicy.shouldRestartAfterEnded(KernelState.ENDED, KernelState.ENDED))
    }
}
