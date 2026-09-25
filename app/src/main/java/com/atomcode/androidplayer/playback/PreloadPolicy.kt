package com.atomcode.androidplayer.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import kotlin.math.abs

/**
 * 邻项预加载优先级策略（R33 自 PlaybackService.AdjacentPreloadControl 抽出为纯函数）。
 *
 * 优先级模型（rankingData = 队列下标）：
 * - 当前项/相邻 ±1 项：缓存开头 5s（切项起播秒开）
 * - ±2 项：prep 到 source 可播
 * - 更远：不预载（带宽与内存让位给当前播放）
 */
@UnstableApi
object PreloadPolicy {

    /** 邻项缓存时长（毫秒）。R62 单位回归修复：media3 1.11 把 PreloadStatus 全链从 µs
     *  迁移到 ms（字段改名 durationUs→durationMs，javap 实测 1.11.0：CACHED 分支直传
     *  preCache(startPositionMs, durationMs)，LOADED 分支用 Util.msToUs 反推µs），
     *  而旧值 5_000_000 按 ms 解释 = 5000 秒 ≈ 邻项**全量预下载**——升级时签名未变、
     *  编译器静默放过。现改显式 ms。 */
    const val NEIGHBOR_CACHE_MS = 5_000L

    /** 距离 → 预加载目标态 */
    fun targetFor(rankingData: Int, currentPlayingIndex: Int): DefaultPreloadManager.PreloadStatus {
        val distance = abs(rankingData - currentPlayingIndex)
        return when (distance) {
            0, 1 -> DefaultPreloadManager.PreloadStatus.specifiedRangeCached(NEIGHBOR_CACHE_MS)
            2 -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED
            else -> DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_NOT_PRELOADED
        }
    }
}
