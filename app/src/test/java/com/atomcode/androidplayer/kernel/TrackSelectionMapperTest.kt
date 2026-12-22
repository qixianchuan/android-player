package com.atomcode.androidplayer.kernel

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.atomcode.androidplayer.kernel.TrackSelectable.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R45：轨道映射/选择参数构造纯逻辑单测（TrackSelectionMapper）。
 *
 * 回归目标（本次 review 修的真 bug）：自适应组（HLS/DASH 多档清晰度）必须逐档展开，
 * 且 select 要落到具体轨道下标，而不是永远锁组内 0 号轨。
 *
 * 夹具注意：Media3 的 `TrackGroup.verifyCorrectness` 要求同组各 Format 语言一致
 * （同组 = 同一内容的不同编码/档位），故"多语言"场景必须构造成多个组。
 */
class TrackSelectionMapperTest {

    // R76：声道文案改为注入；测试用中文标签保持原有断言口径
    private val zhLabels = TrackSelectionMapper.AudioChannelLabels(
        mono = "单声道",
        stereo = "立体声",
        multiChannelFormat = "%1\$d声道",
    )

    // —— 测试夹具：手工构造 Tracks（与 ExoPlayer 运行期结构一致） ——

    private fun videoFormat(label: String?, width: Int, height: Int): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setLabel(label)
            .setWidth(width)
            .setHeight(height)
            .build()

    private fun audioFormat(language: String?, channelCount: Int = 0, bitrate: Int = 0): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setLanguage(language)
            .apply {
                if (channelCount > 0) setChannelCount(channelCount)
                // Media3 1.11 的 Builder 无 setBitrate（javap 实测），只有 average/peak；
                // Format.bitrate 读取字段仍在，写入 averageBitrate 即等价
                if (bitrate > 0) setAverageBitrate(bitrate)
            }
            .build()

    private fun textFormat(language: String?): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.TEXT_VTT)
            .setLanguage(language)
            .build()

    private fun unknownFormat(): Format =
        Format.Builder().setSampleMimeType(null).build()

    /** 一组 = 一个渲染器的一个 TrackGroup（自适应流的多个档位同组） */
    private fun group(
        vararg formats: Format,
        selected: BooleanArray = BooleanArray(formats.size),
    ): Tracks.Group = Tracks.Group(
        TrackGroup(*formats),
        /* adaptiveSupported = */ formats.size > 1,
        IntArray(formats.size) { C.FORMAT_HANDLED },
        selected,
    )

    private fun tracksOf(vararg groups: Tracks.Group): Tracks = Tracks(groups.toList())

    // —— 逐档展开（bug 回归） ——

    @Test
    fun `adaptive video group expands one entry per rendition`() {
        val tracks = tracksOf(
            group(videoFormat("240p", 426, 240), videoFormat("720p", 1280, 720), videoFormat("1080p", 1920, 1080))
        )
        val list = TrackSelectionMapper.availableTracks(tracks)

        assertEquals(3, list.size)
        assertEquals(listOf("240p", "720p", "1080p"), list.map { it.label })
        assertEquals(listOf(0, 1, 2), list.map { it.trackIndex })
        assertTrue("同一组内所有档位的组下标应相同", list.all { it.index == 0 })
        assertTrue(list.all { it.type == TrackType.VIDEO })
    }

    @Test
    fun `multi language audio stays one entry per group`() {
        // 多语言音轨在 Media3 里是多组（同组语言必须一致），仍是一条语言一条
        val tracks = tracksOf(group(audioFormat("en")), group(audioFormat("zh")))
        val list = TrackSelectionMapper.availableTracks(tracks)

        assertEquals(2, list.size)
        assertEquals(listOf("en", "zh"), list.map { it.label })
        assertEquals(listOf(0, 1), list.map { it.index })
        assertEquals(listOf(0, 0), list.map { it.trackIndex })
    }

    @Test
    fun `same label tracks inside a group collapse into one entry`() {
        // 兜底：展示名完全一致（语言、声道、码率都相同或都缺失）→ 只出一条，避免同名条目刷屏
        val tracks = tracksOf(group(audioFormat("en"), audioFormat("en")))
        val list = TrackSelectionMapper.availableTracks(tracks)

        assertEquals(1, list.size)
        assertEquals("en", list[0].label)
        assertEquals(0, list[0].trackIndex)
    }

    @Test
    fun `audio renditions distinguished by channel or bitrate expand instead of collapsing`() {
        // R50 细化：同语言多编码档音轨此前展示名逐字相同而被折叠成一条，用户选不到 5.1 / 高码率档；
        // 展示名带上声道与码率后即可区分，两条都应展开且可分别选中
        val tracks = tracksOf(
            group(
                audioFormat("en", channelCount = 2, bitrate = 128_000),
                audioFormat("en", channelCount = 6, bitrate = 384_000),
            )
        )
        val list = TrackSelectionMapper.availableTracks(tracks, zhLabels)

        assertEquals(2, list.size)
        assertEquals(listOf("en · 立体声 · 128kbps", "en · 5.1 · 384kbps"), list.map { it.label })
        assertEquals(listOf(0, 1), list.map { it.trackIndex })
    }

    @Test
    fun `channel labels are injectable and multi channel format carries count`() {
        val en = TrackSelectionMapper.AudioChannelLabels(
            mono = "Mono",
            stereo = "Stereo",
            multiChannelFormat = "%1\$d ch",
        )
        assertEquals(
            "en · Mono",
            TrackSelectionMapper.labelOf(TrackType.AUDIO, audioFormat("en", channelCount = 1), en),
        )
        assertEquals(
            "en · 4 ch",
            TrackSelectionMapper.labelOf(TrackType.AUDIO, audioFormat("en", channelCount = 4), en),
        )
        assertEquals(
            "en · 立体声",
            TrackSelectionMapper.labelOf(TrackType.AUDIO, audioFormat("en", channelCount = 2), zhLabels),
        )
    }

    @Test
    fun `default channel labels are non localized fallback`() {
        assertEquals(
            "en · Stereo",
            TrackSelectionMapper.labelOf(TrackType.AUDIO, audioFormat("en", channelCount = 2)),
        )
    }

    @Test
    fun `audio label carries channel layout and bitrate when present`() {
        assertEquals(
            "zh · 5.1 · 256kbps",
            TrackSelectionMapper.labelOf(
                TrackType.AUDIO,
                audioFormat("zh", channelCount = 6, bitrate = 256_000),
                zhLabels,
            ),
        )
        assertEquals(
            "en · 立体声",
            TrackSelectionMapper.labelOf(TrackType.AUDIO, audioFormat("en", channelCount = 2), zhLabels),
        )
        // 声道/码率缺失时退回纯语言（既有语义不变）
        assertEquals("en", TrackSelectionMapper.labelOf(TrackType.AUDIO, audioFormat("en")))
    }

    @Test
    fun `group and track indexes combine across mixed groups`() {
        val tracks = tracksOf(
            group(videoFormat("720p", 1280, 720), videoFormat("1080p", 1920, 1080)),
            group(audioFormat("en")),
            group(textFormat("zh")),
        )
        val list = TrackSelectionMapper.availableTracks(tracks)

        assertEquals(listOf(0, 0, 1, 2), list.map { it.index })
        assertEquals(listOf(0, 1, 0, 0), list.map { it.trackIndex })
        assertEquals(
            listOf(TrackType.VIDEO, TrackType.VIDEO, TrackType.AUDIO, TrackType.TEXT),
            list.map { it.type },
        )
    }

    @Test
    fun `per track selection flag is reported for expanded groups`() {
        val tracks = tracksOf(
            group(
                videoFormat("240p", 426, 240),
                videoFormat("1080p", 1920, 1080),
                selected = booleanArrayOf(false, true),
            )
        )
        val list = TrackSelectionMapper.availableTracks(tracks)

        assertEquals(listOf(false, true), list.map { it.isSelected })
    }

    @Test
    fun `unsupported track types are skipped`() {
        val tracks = tracksOf(group(unknownFormat()), group(videoFormat("720p", 1280, 720)))
        val list = TrackSelectionMapper.availableTracks(tracks)

        assertEquals(1, list.size)
        assertEquals(TrackType.VIDEO, list[0].type)
        assertEquals("720p", list[0].label)
    }

    // —— 展示名 ——

    @Test
    fun `video label falls back to resolution when label missing`() {
        assertEquals(
            "640x360",
            TrackSelectionMapper.labelOf(TrackType.VIDEO, videoFormat(null, 640, 360)),
        )
    }

    @Test
    fun `audio and text prefer language then label then generic name`() {
        assertEquals("en", TrackSelectionMapper.labelOf(TrackType.AUDIO, audioFormat("en")))
        assertEquals("subtitle", TrackSelectionMapper.labelOf(TrackType.TEXT, textFormat(null)))
        assertEquals("zh", TrackSelectionMapper.labelOf(TrackType.TEXT, textFormat("zh")))
    }

    // —— 选择：落到具体轨道（bug 回归） ——

    @Test
    fun `select pins the requested rendition not track zero`() {
        val video = group(videoFormat("240p", 426, 240), videoFormat("1080p", 1920, 1080))
        val tracks = tracksOf(video)

        val params = TrackSelectionMapper.select(tracks, TrackSelectionParameters.DEFAULT, 0, 1)
        val override = params.overrides[video.mediaTrackGroup]

        assertNotNull("override 必须落在该 TrackGroup 上", override)
        assertEquals(1, override!!.trackIndices.size)
        assertEquals(1, override.trackIndices[0].toInt())
    }

    @Test
    fun `select keeps overrides of other types independent`() {
        val video = group(videoFormat("240p", 426, 240), videoFormat("1080p", 1920, 1080))
        val audio = group(audioFormat("en"))
        val tracks = tracksOf(video, audio)

        val afterVideo = TrackSelectionMapper.select(tracks, TrackSelectionParameters.DEFAULT, 0, 1)
        val afterAudio = TrackSelectionMapper.select(tracks, afterVideo, 1, 0)

        assertEquals(2, afterAudio.overrides.size)
        assertEquals(1, afterAudio.overrides[video.mediaTrackGroup]!!.trackIndices[0].toInt())
        assertEquals(0, afterAudio.overrides[audio.mediaTrackGroup]!!.trackIndices[0].toInt())
    }

    @Test
    fun `select replaces previous override of the same type`() {
        val first = group(videoFormat("240p", 426, 240), videoFormat("1080p", 1920, 1080))
        val second = group(videoFormat("480p", 854, 480), videoFormat("2160p", 3840, 2160))
        val tracks = tracksOf(first, second)

        val afterFirst = TrackSelectionMapper.select(tracks, TrackSelectionParameters.DEFAULT, 0, 1)
        val afterSecond = TrackSelectionMapper.select(tracks, afterFirst, 1, 0)

        assertEquals("同类型只保留最后一次选择", 1, afterSecond.overrides.size)
        assertNotNull(afterSecond.overrides[second.mediaTrackGroup])
    }

    @Test
    fun `out of range selection is a no-op`() {
        val video = group(videoFormat("240p", 426, 240))
        val tracks = tracksOf(video)
        val base = TrackSelectionParameters.DEFAULT

        assertSame(base, TrackSelectionMapper.select(tracks, base, groupIndex = 0, trackIndex = 5))
        assertSame(base, TrackSelectionMapper.select(tracks, base, groupIndex = 9, trackIndex = 0))
    }

    // —— R62 A6：expectedType 把关（manifest 刷新窗口内下标漂移不得锁错轨） ——

    @Test
    fun `select rejects when group type no longer matches expected`() {
        // 枚举时 1 号组是视频，点击前 manifest 刷新重排成音频组——按旧 index 锁清晰度
        // 会实际锁到音轨（自适应被关）；expectedType 不符必须原样拒绝
        val video = group(videoFormat("240p", 426, 240), videoFormat("1080p", 1920, 1080))
        val audio = group(audioFormat("en"))
        val tracks = tracksOf(video, audio)
        val base = TrackSelectionParameters.DEFAULT

        assertSame(
            "期望视频但 1 号组是音频 → 拒绝",
            base,
            TrackSelectionMapper.select(tracks, base, groupIndex = 1, trackIndex = 0, expectedType = TrackType.VIDEO),
        )
        // 类型相符 → 正常落 override
        val ok = TrackSelectionMapper.select(tracks, base, groupIndex = 1, trackIndex = 0, expectedType = TrackType.AUDIO)
        assertNotNull(ok.overrides[audio.mediaTrackGroup])
        // 不传 expectedType 保持旧行为（不知期望类型的调用方不受影响）
        assertNotSame(base, TrackSelectionMapper.select(tracks, base, groupIndex = 1, trackIndex = 0, expectedType = null))
    }

    @Test
    fun `auto select clears overrides of all types`() {
        val video = group(videoFormat("240p", 426, 240), videoFormat("1080p", 1920, 1080))
        val pinned = TrackSelectionParameters.DEFAULT.buildUpon()
            .addOverride(TrackSelectionOverride(video.mediaTrackGroup, 0))
            .build()

        val auto = TrackSelectionMapper.autoSelect(pinned)

        assertTrue("恢复自动后不应残留任何 override", auto.overrides.isEmpty())
    }
}
