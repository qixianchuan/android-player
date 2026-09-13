package com.atomcode.androidplayer.kernel

/**
 * 可选扩展接口：轨道选择（06 草案 §四 "能力扩展：差异不进核心接口"）。
 *
 * Media3 强项（清晰度/音轨/字幕切换），ijk 弱支持——所以不进核心接口，
 * 核心层通过 `kernel is TrackSelectable` 探测能力，UI 按需展示。
 */
interface TrackSelectable {

    enum class TrackType { VIDEO, AUDIO, TEXT }

    data class TrackInfo(
        val type: TrackType,
        val index: Int,        // groups 下标（Media3 currentTracks.groups 的索引）
        /** 组内轨道下标。自适应组（HLS/DASH 多档清晰度、多音轨）里"一条可选内容"是轨道而非组，
         *  必须两维定位才能选到具体档位（R45 修复：此前只按组枚举且固定选 0 号轨） */
        val trackIndex: Int,
        val label: String,     // 展示名，如 "1080p" / "English"
        val isSelected: Boolean,
    )

    /** 当前媒体可用的轨道（未加载完成返回空列表）；一组内的多档内容逐条展开 */
    fun availableTracks(): List<TrackInfo>

    /** 选中某条轨道（入参直接来自 availableTracks）；传入 null 恢复自动选择 */
    fun selectTrack(track: TrackInfo?)
}
