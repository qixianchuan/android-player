package com.atomcode.androidplayer.util

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * R33：流类型识别纯逻辑单测（自 MainActivity.guessMime/resolveSubtitleMime 抽出）。
 */
class StreamTypesTest {

    // —— guessMime：流容器识别 ——

    @Test
    fun `m3u8 maps to HLS`() {
        assertEquals(StreamTypes.MIME_HLS, StreamTypes.guessMime("https://a.com/x36xhzz.m3u8"))
    }

    @Test
    fun `mpd maps to DASH`() {
        assertEquals(StreamTypes.MIME_DASH, StreamTypes.guessMime("https://a.com/bbb_30fps.mpd"))
    }

    @Test
    fun `extension detection ignores query and case`() {
        assertEquals(StreamTypes.MIME_HLS, StreamTypes.guessMime("https://a.com/live.M3U8?token=abc"))
        assertEquals(StreamTypes.MIME_DASH, StreamTypes.guessMime("https://a.com/v.MPD#track=1"))
    }

    @Test
    fun `mp4 direct link returns null for uri sniffing`() {
        assertNull(StreamTypes.guessMime("https://a.com/BigBuckBunny.mp4"))
        assertNull(StreamTypes.guessMime("content://media/external/video/123"))
    }

    // —— guessSubtitleMime：字幕 MIME 兜底 ——

    @Test
    fun `system mime wins when not text-plain`() {
        assertEquals(
            "application/x-subrip",
            StreamTypes.guessSubtitleMime("subs.srt", "application/x-subrip"),
        )
    }

    @Test
    fun `text-plain falls back to extension vtt`() {
        assertEquals(
            MimeTypes.TEXT_VTT,
            StreamTypes.guessSubtitleMime("movie.vtt", "text/plain"),
        )
    }

    @Test
    fun `text-plain or unknown falls back to SRT`() {
        // .srt 被 ROM 报成 text/plain 的真实场景（07 专题四坑）
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            StreamTypes.guessSubtitleMime("movie.srt", "text/plain"),
        )
    }

    @Test
    fun `text-plain with parameters still falls back to extension`() {
        // R57：`text/plain; charset=utf-8` 不剥参数会漏过 text/plain 兜底
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            StreamTypes.guessSubtitleMime("movie.srt", "text/plain; charset=utf-8"),
        )
    }

    @Test
    fun `unknown extension returns null instead of assuming srt`() {
        // R57：.ass/.ssa 一律当 SRT 会解析成乱码字幕；null 交上层不设 MIME 按内容探测
        assertNull(StreamTypes.guessSubtitleMime("movie.ass", "text/plain"))
        assertNull(StreamTypes.guessSubtitleMime("no_ext", null))
    }
}
