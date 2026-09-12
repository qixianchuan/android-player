package com.atomcode.androidplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * R33：播放历史 meta 编解码纯逻辑单测（自 PlaybackPositionStore 抽出）。
 * 格式：mediaId|title|ts，title 可含 |（首个/末个 | 之间），非法输入必须拒绝而非静默解析。
 */
class HistoryMetaCodecTest {

    @Test
    fun `encode decode roundtrip`() {
        val raw = HistoryMetaCodec.encode("https://a.com/v.mp4", "v.mp4", 1700000000000L)
        val meta = HistoryMetaCodec.decode(raw)!!
        assertEquals("https://a.com/v.mp4", meta.mediaId)
        assertEquals("v.mp4", meta.title)
        assertEquals(1700000000000L, meta.ts)
    }

    @Test
    fun `title containing pipe survives roundtrip`() {
        val raw = HistoryMetaCodec.encode("id1", "a|b|c", 42L)
        val meta = HistoryMetaCodec.decode(raw)!!
        assertEquals("a|b|c", meta.title)
        assertEquals("id1", meta.mediaId)
        assertEquals(42L, meta.ts)
    }

    @Test
    fun `malformed input rejected`() {
        assertNull(HistoryMetaCodec.decode(""))            // 空
        assertNull(HistoryMetaCodec.decode("no-separator")) // 无 |
        assertNull(HistoryMetaCodec.decode("|title|123"))   // mediaId 空（first<=0）
        assertNull(HistoryMetaCodec.decode("id|title"))     // 缺 ts 字段
        assertNull(HistoryMetaCodec.decode("id|title|abc")) // ts 非数字
    }
}
