package com.atomcode.androidplayer.kernel

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackInfo
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackType

/**
 * Media3 轨道映射与选择参数构造（R45 自 Media3ControllerKernel 抽出为纯逻辑，纳入测试网）。
 *
 * 为什么必须能按"轨道"而非只能按"组"枚举（本次 review 修的真 bug）：
 * Media3 的 `Tracks.groups` 一组 = 一个渲染器的一个 TrackGroup，自适应流（HLS/DASH 多档清晰度）
 * 的全部档位都落在同一个 TrackGroup 内。此前 `availableTracks` 一组只产出一条（取
 * `getTrackFormat(0)` 当 label），`selectTrack` 又固定选组内 0 号轨——于是"清晰度切换"实际
 * 只能锁到第 0 档（通常是码率最低那档），顺带把自适应码率切换关掉。
 *
 * 枚举策略（兼顾两类组的现实差异）：
 * - 组内展示名有区分度（多档清晰度、字幕变体）→ 逐条展开，override 精确落到该轨道；
 * - 组内展示名一致（同一语言的多编码档音轨）→ 只出一条，避免 UI 出现一串同名条目。
 * 注：Media3 要求同一 TrackGroup 内各 Format 语言一致（`TrackGroup.verifyCorrectness`），
 * 因此"多语言音轨"天然是多组，仍是一条语言一条。
 *
 * 同时不再调用 `setDisabledTrackTypes`：旧实现会把"同类型其它组"的类型整体禁掉，而
 * Media3 中禁用的类型不会被 override 救回——同类型多组时会出现选完反而没有该类型轨道的
 * 情况。同类型组间的互斥改用 `clearOverridesOfType(type)` 表达。
 */
object TrackSelectionMapper {

    /** 单组枚举上限（防御异常构造的巨型组；正常自适应组不超过几十档） */
    private const val MAX_TRACKS_PER_GROUP = 64

    /** Tracks → UI 可选轨道列表（组内逐轨展开，label 取各轨自己的 Format） */
    fun availableTracks(tracks: Tracks): List<TrackInfo> {
        val out = mutableListOf<TrackInfo>()
        tracks.groups.forEachIndexed { groupIndex, group ->
            val type = typeOf(group.type) ?: return@forEachIndexed
            val count = group.length.coerceAtMost(MAX_TRACKS_PER_GROUP)
            val entries = (0 until count).map { index ->
                index to labelOf(type, group.getTrackFormat(index))
            }
            // 组内各轨展示名完全一致时只出一条：Media3 里"同一语言的多编码档音轨"同组、
            // 展示名（语言）相同，逐条展开会让 UI 出现一串同名条目；而清晰度（1080p/720p）
            // 或字幕变体这类有区分度的组照旧逐条展开。
            val collapsed = entries.map { it.second }.distinct().size <= 1
            if (collapsed) {
                val (trackIndex, label) = entries.first()
                out.add(
                    TrackInfo(
                        type = type,
                        index = groupIndex,
                        trackIndex = trackIndex,
                        label = label,
                        isSelected = group.isSelected,
                    )
                )
            } else {
                entries.forEach { (trackIndex, label) ->
                    out.add(
                        TrackInfo(
                            type = type,
                            index = groupIndex,
                            trackIndex = trackIndex,
                            label = label,
                            isSelected = group.isTrackSelected(trackIndex),
                        )
                    )
                }
            }
        }
        return out
    }

    /**
     * 选中某条具体轨道：先清同类型旧 override（同类型组间互斥），再加新 override。
     * 非法下标（组越界 / 轨越界 / 非音视频字幕类型）原样返回入参，不产生副作用。
     */
    fun select(
        tracks: Tracks,
        current: TrackSelectionParameters,
        groupIndex: Int,
        trackIndex: Int,
    ): TrackSelectionParameters {
        val group = tracks.groups.getOrNull(groupIndex) ?: return current
        val media3Type = group.type
        if (typeOf(media3Type) == null) return current // 非音视频字幕类型不参与选择
        if (trackIndex !in 0 until group.length) return current
        return current.buildUpon()
            .clearOverridesOfType(media3Type)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .build()
    }

    /**
     * 恢复自动选择：清掉三类 override。
     *
     * 旧实现这里还会 `setDisabledTrackTypes(emptySet())` 解禁类型——本实现已完全不使用
     * `setDisabledTrackTypes`（同类型互斥改由 `clearOverridesOfType` 表达），没有可解禁的状态，
     * 故该调用随旧逻辑一并去掉（顺带避免 media3 1.11 里它仍是 @UnstableApi 而需要 opt-in）。
     */
    fun autoSelect(current: TrackSelectionParameters): TrackSelectionParameters =
        current.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()

    /** Media3 trackType → 业务枚举；非音视频字幕类型返回 null（UI 不展示） */
    fun typeOf(trackType: Int): TrackType? = when (trackType) {
        C.TRACK_TYPE_VIDEO -> TrackType.VIDEO
        C.TRACK_TYPE_AUDIO -> TrackType.AUDIO
        C.TRACK_TYPE_TEXT -> TrackType.TEXT
        else -> null
    }

    /** 展示名：视频优先 Format.label 再退回分辨率；音频/字幕优先语言（对照原实现语义） */
    fun labelOf(type: TrackType, format: Format): String = when (type) {
        TrackType.VIDEO -> format.label?.takeIf { it.isNotBlank() }
            ?: "${format.width}x${format.height}"
        TrackType.AUDIO -> format.language?.takeIf { it.isNotBlank() }
            ?: format.label?.takeIf { it.isNotBlank() }
            ?: "audio"
        TrackType.TEXT -> format.label?.takeIf { it.isNotBlank() }
            ?: format.language?.takeIf { it.isNotBlank() }
            ?: "subtitle"
    }
}
