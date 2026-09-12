package com.atomcode.androidplayer.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * R33：邻项预加载优先级策略纯逻辑单测（自 PlaybackService.AdjacentPreloadControl 抽出）。
 * 契约：±1 缓存 5s、±2 prep 到可播、更远不预载；当前项与相邻项同档。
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
    fun `neighbor cache duration is 5 seconds`() {
        assertEquals(5_000_000L, PreloadPolicy.NEIGHBOR_CACHE_US)
    }
}
