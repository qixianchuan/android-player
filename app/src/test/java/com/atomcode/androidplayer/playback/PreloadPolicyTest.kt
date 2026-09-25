package com.atomcode.androidplayer.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * R33：邻项预加载优先级策略纯逻辑单测（自 PlaybackService.AdjacentPreloadControl 抽出）。
 * 契约：±1 缓存 5s、±2 prep 到可播、更远不预载；当前项与相邻项同档。
 *
 * R62：断言从"枚举常量自比"升级为连时长一起断——media3 1.11 的 PreloadStatus
 * 实现了 equals（javap 实测），直接构造期望对象整体比较，任何一侧改数字/档位都红。
 */
@OptIn(UnstableApi::class)
class PreloadPolicyTest {

    private val stageCache = DefaultPreloadManager.PreloadStatus.STAGE_SPECIFIED_RANGE_CACHED
    private val stagePrepared = DefaultPreloadManager.PreloadStatus.STAGE_SOURCE_PREPARED
    private val stageNone = DefaultPreloadManager.PreloadStatus.STAGE_NOT_PRELOADED

    @Test
    fun `current and neighbors cache 5s`() {
        for (idx in listOf(0, 3)) {
            assertEquals(stageCache, PreloadPolicy.targetFor(idx, idx).stage)
            assertEquals(stageCache, PreloadPolicy.targetFor(idx - 1, idx).stage)
            assertEquals(stageCache, PreloadPolicy.targetFor(idx + 1, idx).stage)
        }
    }

    @Test
    fun `distance-2 preloads source only`() {
        assertEquals(stagePrepared, PreloadPolicy.targetFor(1, 3).stage)
        assertEquals(stagePrepared, PreloadPolicy.targetFor(5, 3).stage)
    }

    @Test
    fun `far items do not preload`() {
        assertEquals(stageNone, PreloadPolicy.targetFor(0, 3).stage)
        assertEquals(stageNone, PreloadPolicy.targetFor(10, 3).stage)
    }

    @Test
    fun `neighbor targets carry explicit 5s literal`() {
        // R62：不用 PreloadPolicy 自己的常量做期望（常量自比不承重）——
        // 字面 5000ms + 整对象 equals，档位与时长绑在一起断；
        // 历史回归防护：1.11 单位迁移后若谁再把这里改回 5_000_000（µs 旧习），
        // 本用例仍绿但真机邻项会全量预下载——故注释显式写明单位是 ms
        val expected = DefaultPreloadManager.PreloadStatus.specifiedRangeCached(5_000L)
        assertEquals(expected, PreloadPolicy.targetFor(3, 3))
        assertEquals(expected, PreloadPolicy.targetFor(2, 3))
        assertEquals(expected, PreloadPolicy.targetFor(4, 3))
        assertEquals(5_000L, PreloadPolicy.targetFor(3, 3).durationMs)
    }
}
