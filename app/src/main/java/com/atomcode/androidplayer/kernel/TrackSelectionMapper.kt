package com.atomcode.androidplayer.kernel

import android.annotation.SuppressLint
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackInfo
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackType
import java.util.Locale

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
 * - 组内展示名有区分度（多档清晰度、字幕变体、**带声道/码率的音轨**）→ 逐条展开，override 精确落到该轨道；
 * - 组内展示名仍然完全一致（无法从 Format 区分，如标签与声道码率都缺失）→ 只出一条，避免 UI 一串同名条目。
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

    /**
     * R76：声道展示名的可注入文案（纯逻辑不直接依赖 Android 资源）。
     * - mono / stereo：1 / 2 声道标签；
     * - multiChannelFormat：3 声道以上的格式串（如 `%1$d声道`），接收声道数一个参数；
     * - 5.1 / 7.1 为业界布局记号，不随语言变化，仍用字面量。
     * [DEFAULT] 是不依赖 Context 的英文兜底（测试/无 Context 场景）；真实 UI 走 [audioLabels] 注入本地化文案。
     */
    data class AudioChannelLabels(
        val mono: String,
        val stereo: String,
        val multiChannelFormat: String,
    ) {
        fun channelLabel(channels: Int): String? = when (channels) {
            1 -> mono
            2 -> stereo
            6 -> "5.1"
            8 -> "7.1"
            in 3..Int.MAX_VALUE -> String.format(Locale.getDefault(), multiChannelFormat, channels)
            else -> null
        }

        companion object {
            val DEFAULT = AudioChannelLabels(
                mono = "Mono",
                stereo = "Stereo",
                multiChannelFormat = "%1\$d channels",
            )
        }
    }

    /** 从应用资源构建声道标签（UI 入口由内核层调用） */
    fun audioLabels(context: Context): AudioChannelLabels = AudioChannelLabels(
        mono = context.getString(R.string.track_channel_mono),
        stereo = context.getString(R.string.track_channel_stereo),
        multiChannelFormat = context.getString(R.string.track_channel_multi_format),
    )

    /** Tracks → UI 可选轨道列表（组内逐轨展开，label 取各轨自己的 Format） */
    fun availableTracks(
        tracks: Tracks,
        labels: AudioChannelLabels = AudioChannelLabels.DEFAULT,
    ): List<TrackInfo> {
        val out = mutableListOf<TrackInfo>()
        tracks.groups.forEachIndexed { groupIndex, group ->
            val type = typeOf(group.type) ?: return@forEachIndexed
            val count = group.length.coerceAtMost(MAX_TRACKS_PER_GROUP)
            val entries = (0 until count).map { index ->
                index to labelOf(type, group.getTrackFormat(index), labels)
            }
            // 组内展示名完全一致时只出一条（R50 起音轨展示名含声道/码率，故"多编码档"通常已可区分）；
            // 兜底场景：Format 连语言、声道、码率都没有，展开只会得到一串同名条目。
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
     *
     * R62：新增 expectedType 把关——UI 枚举与用户点击之间 manifest 可能刷新，
     * groups 下标重新排布后按旧 groupIndex 锁清晰度可能实际锁到音轨（自适应被关）。
     * 类型不符一律拒绝（原样返回 current）。
     */
    fun select(
        tracks: Tracks,
        current: TrackSelectionParameters,
        groupIndex: Int,
        trackIndex: Int,
        expectedType: TrackType? = null,
    ): TrackSelectionParameters {
        val group = tracks.groups.getOrNull(groupIndex) ?: return current
        val media3Type = group.type
        val type = typeOf(media3Type) ?: return current // 非音视频字幕类型不参与选择
        if (expectedType != null && type != expectedType) return current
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

    /**
     * 展示名：视频优先 Format.label 再退回分辨率；音频优先语言并附**声道布局与码率**
     * （R50：同语言多编码档音轨此前展示名完全相同 → 被折叠成一条，用户选不到 5.1 / 高码率档）；
     * 字幕优先 label 再退回语言。
     *
     * 关于下面这行 `@SuppressLint`（R51 补）：`Format.bitrate` 在 media3 1.11 仍是
     * `@UnstableApi`，而本项目的 lint 门禁是 `abortOnError = true` + baseline——
     * **新增**用法会让 `lintDebug` 直接失败（R50 提交后 CI 门禁即为红，见走查报告 §1）。
     * 这里选择在**调用点**显式豁免，而不是往 `lint-baseline.xml` 加条目：
     * 基线的语义是"存量待清"，新增用法应当是一次就地可见、可被 review 的决定
     * （符合 R41"新增按 Error 拦截"的约定）。media3 转稳后删掉这行注解即可。
     * 另注：`Format.channelCount` 是稳定的，无需豁免。
     */
    @SuppressLint("UnsafeOptInUsageError")
    fun labelOf(
        type: TrackType,
        format: Format,
        labels: AudioChannelLabels = AudioChannelLabels.DEFAULT,
    ): String = when (type) {
        TrackType.VIDEO -> format.label?.takeIf { it.isNotBlank() }
            ?: "${format.width}x${format.height}"
        TrackType.AUDIO -> {
            val base = format.language?.takeIf { it.isNotBlank() }
                ?: format.label?.takeIf { it.isNotBlank() }
                ?: "audio"
            val extras = buildList {
                labels.channelLabel(format.channelCount)?.let { add(it) }
                if (format.bitrate > 0) add("${format.bitrate / 1000}kbps")
            }
            if (extras.isEmpty()) base else "$base · ${extras.joinToString(" · ")}"
        }
        TrackType.TEXT -> format.label?.takeIf { it.isNotBlank() }
            ?: format.language?.takeIf { it.isNotBlank() }
            ?: "subtitle"
    }
}
