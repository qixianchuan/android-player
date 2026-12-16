package com.atomcode.androidplayer.kernel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R71：三家内核共用进度轮询骨架 [KernelPollingDriver] 的确定性单测（注入假调度器，纯 JUnit）。
 *
 * 钉住的语义（抽离前分散在三份复制品里，靠本测试防回归）：
 * - ijk / Cast 口径：默认延迟一个间隔后首次 tick；Media3 口径：`start(immediate = true)` 立即首 tick；
 * - tick 后按间隔自动续排；
 * - start/stop 幂等；stop 撤销未执行 tick，失效 Runnable 再执行也不回调；
 * - onTick 内 stop 后不再续排（旧三份实现会多挂一次空跑）；
 * - 自定义间隔同时作用于首 tick 与续排。
 */
class KernelPollingDriverTest {

    private class FakeScheduler : KernelPollingDriver.Scheduler {
        val immediate = ArrayDeque<Runnable>()
        val delayed = ArrayDeque<Runnable>()
        val delays = mutableListOf<Long>()

        override fun post(runnable: Runnable) {
            immediate.addLast(runnable)
        }

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            delays += delayMs
            delayed.addLast(runnable)
        }

        override fun remove(runnable: Runnable) {
            immediate.remove(runnable)
            delayed.remove(runnable)
        }

        fun runImmediate() = immediate.removeFirst().run()
        fun runDelayed() = delayed.removeFirst().run()
    }

    @Test
    fun `default start waits one interval before first tick (ijk and cast parity)`() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val driver = KernelPollingDriver(scheduler = scheduler) { ticks++ }

        driver.start()

        assertEquals(0, ticks)
        assertTrue(scheduler.immediate.isEmpty())
        assertEquals(1, scheduler.delayed.size)
        assertEquals(500L, scheduler.delays.single())

        scheduler.runDelayed()
        assertEquals(1, ticks)
        // tick 后自动续排下一次（仍按同一间隔）
        assertEquals(1, scheduler.delayed.size)
        assertEquals(listOf(500L, 500L), scheduler.delays)
    }

    @Test
    fun `immediate start ticks right away then keeps interval (media3 parity)`() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val driver = KernelPollingDriver(scheduler = scheduler) { ticks++ }

        driver.start(immediate = true)

        assertEquals(0, ticks)
        assertEquals(1, scheduler.immediate.size)
        assertTrue(scheduler.delayed.isEmpty())

        scheduler.runImmediate()
        assertEquals(1, ticks)
        assertEquals(1, scheduler.delayed.size)
        assertEquals(500L, scheduler.delays.single())

        scheduler.runDelayed()
        assertEquals(2, ticks)
        assertEquals(1, scheduler.delayed.size)
    }

    @Test
    fun `start is idempotent while running`() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val driver = KernelPollingDriver(scheduler = scheduler) { ticks++ }

        driver.start()
        driver.start()
        driver.start(immediate = true)

        assertEquals(1, scheduler.delayed.size)
        assertTrue(scheduler.immediate.isEmpty())
        scheduler.runDelayed()
        assertEquals(1, ticks)
        assertEquals(1, scheduler.delayed.size)
    }

    @Test
    fun `stop cancels pending tick and makes stale runnable a no-op`() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val driver = KernelPollingDriver(scheduler = scheduler) { ticks++ }

        driver.start()
        val stale = scheduler.delayed.removeFirst() // 模拟已出队但 stop 后仍被执行的回调
        driver.stop()
        assertTrue(scheduler.delayed.isEmpty())
        assertTrue(scheduler.immediate.isEmpty())

        stale.run()
        assertEquals(0, ticks)
        // 早退后不续排
        assertTrue(scheduler.delayed.isEmpty())
        // stop 幂等
        driver.stop()
        assertTrue(scheduler.delayed.isEmpty())
    }

    @Test
    fun `can restart after stop and switched immediate mode`() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val driver = KernelPollingDriver(scheduler = scheduler) { ticks++ }

        driver.start()
        scheduler.runDelayed()
        assertEquals(1, ticks)
        driver.stop()
        assertTrue(scheduler.delayed.isEmpty())

        driver.start(immediate = true)
        assertEquals(1, scheduler.immediate.size)
        scheduler.runImmediate()
        assertEquals(2, ticks)
        assertEquals(1, scheduler.delayed.size)
    }

    @Test
    fun `stop inside onTick does not reschedule`() {
        val scheduler = FakeScheduler()
        var ticks = 0
        lateinit var driver: KernelPollingDriver
        driver = KernelPollingDriver(scheduler = scheduler) {
            ticks++
            driver.stop() // 回调内停止（进度回调驱动会话收尾的边界情形）
        }

        driver.start(immediate = true)
        scheduler.runImmediate()

        assertEquals(1, ticks)
        assertTrue(scheduler.delayed.isEmpty())
        assertTrue(scheduler.immediate.isEmpty())
    }

    @Test
    fun `custom interval is used for both first tick and reschedule`() {
        val scheduler = FakeScheduler()
        var ticks = 0
        val driver = KernelPollingDriver(intervalMs = 250L, scheduler = scheduler) { ticks++ }

        driver.start()
        scheduler.runDelayed()
        scheduler.runDelayed()

        assertEquals(2, ticks)
        assertEquals(listOf(250L, 250L, 250L), scheduler.delays)
    }
}