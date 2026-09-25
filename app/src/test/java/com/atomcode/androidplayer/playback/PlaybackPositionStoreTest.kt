package com.atomcode.androidplayer.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R39：PlaybackPositionStore 真依赖测试（Robolectric，SharedPreferences 路径）。
 * R33 规划项兑现——>95% 清除规则此前因无 Android 依赖注入手段一直无真用例。
 * 覆盖：save/get 往返、>95% 清除、<=0 删除、直播流跳过、防抖、历史聚合。
 * R62：双 SDK 矩阵（34 下限代表段 + 36 = targetSdk）；94% 用例从"只断 >0"改为
 * 精确回读断点值——旧断言即使存错任意正数也绿，不承重。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36])
class PlaybackPositionStoreTest {

    private lateinit var store: PlaybackPositionStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        store = PlaybackPositionStore(context)
        store.clearAll()
    }

    // —— save/get 往返 ——

    @Test
    fun `save then get roundtrip`() {
        assertTrue(store.save("video1", 60_000L, 100_000L))
        assertEquals(60_000L, store.get("video1"))
    }

    @Test
    fun `get returns -1 when no record`() {
        assertEquals(-1L, store.get("missing"))
    }

    // —— >95% 清除规则（R33 规划项核心） ——

    @Test
    fun `position above 95 percent clears existing record`() {
        store.save("video1", 60_000L, 100_000L)
        assertEquals(60_000L, store.get("video1"))
        // 96%：看完，清除
        assertFalse(store.save("video1", 96_000L, 100_000L))
        assertEquals(-1L, store.get("video1"))
    }

    @Test
    fun `position just below 95 percent is kept`() {
        store.save("video1", 94_000L, 100_000L)
        // R62：精确断回读值（旧版只断 >0：写入错位/截断任何正数都能绿，不承重）
        assertEquals(94_000L, store.get("video1"))
    }

    @Test
    fun `position at exactly 95 percent clears`() {
        store.save("video1", 60_000L, 100_000L)
        // 95000*100 == 100000*95：边界命中清除（>95% 规则用 >= 语义）
        assertFalse(store.save("video1", 95_000L, 100_000L))
        assertEquals(-1L, store.get("video1"))
    }

    // —— <=0 / 直播流边界 ——

    @Test
    fun `non-positive position clears existing record`() {
        store.save("video1", 60_000L, 100_000L)
        assertFalse(store.save("video1", 0L, 100_000L))
        assertEquals(-1L, store.get("video1"))
    }

    @Test
    fun `live stream with zero duration is skipped`() {
        assertFalse(store.save("live1", 60_000L, 0L))
        assertEquals(-1L, store.get("live1"))
    }

    @Test
    fun `blank mediaId is rejected`() {
        assertFalse(store.save("", 60_000L, 100_000L))
        assertEquals(-1L, store.get(""))
    }

    // —— 防抖：值未变不重复写 ——

    @Test
    fun `same value save is debounced`() {
        assertTrue(store.save("video1", 60_000L, 100_000L))
        assertFalse(store.save("video1", 60_000L, 100_000L)) // 值未变
    }

    // —— meta 与历史聚合 ——

    @Test
    fun `saveMeta with history and clear removes both`() {
        store.save("video1", 60_000L, 100_000L)
        store.saveMeta("video1", "标题A")
        val history = store.allHistory()
        assertEquals(1, history.size)
        assertEquals("video1", history[0].mediaId)
        assertEquals("标题A", history[0].title)
        assertEquals(60_000L, history[0].positionMs)
        // 清除：pos + meta 一起走
        store.clear("video1")
        assertTrue(store.allHistory().isEmpty())
        assertEquals(-1L, store.get("video1"))
    }

    @Test
    fun `history entry without position is excluded`() {
        // 只有 meta 没有断点：不应出现在历史里（saveMeta 单独调用场景）
        store.saveMeta("video2", "无断点")
        assertTrue(store.allHistory().isEmpty())
    }

    @Test
    fun `history sorted by lastTs descending`() {
        store.save("a", 10_000L, 100_000L)
        store.saveMeta("a", "old")
        Thread.sleep(5) // ts 粒度 ms，保证可区分
        store.save("b", 20_000L, 100_000L)
        store.saveMeta("b", "new")
        val ids = store.allHistory().map { it.mediaId }
        assertEquals(listOf("b", "a"), ids)
    }
}
