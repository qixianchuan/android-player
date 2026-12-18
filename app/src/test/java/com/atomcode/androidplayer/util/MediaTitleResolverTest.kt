package com.atomcode.androidplayer.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R74：历史/收藏/队列标题解析的回归网。
 *
 * 守护 R73 冒烟实测缺陷不再回归：本地 content://media/.../<numericId> 必须解析出
 * 文件名（DISPLAY_NAME），而不是把 MediaStore 数字 id 当标题。
 * 纯 JUnit，不依赖 Android Context（解析逻辑经注入 lookup 隔离）。
 */
class MediaTitleResolverTest {

    @Test
    fun `preferred title wins and is trimmed`() {
        val r = MediaTitleResolver.resolveWith(
            mediaId = "content://media/external/video/media/1000000058",
            preferredTitle = "  我的视频.mp4  ",
            lookup = { "ignored.mp4" },
        )
        assertEquals("我的视频.mp4", r)
    }

    @Test
    fun `blank preferred title is ignored`() {
        val r = MediaTitleResolver.resolveWith(
            mediaId = "content://media/external/video/media/1000000058",
            preferredTitle = "   ",
            lookup = { "androidplayer-smoke.mp4" },
        )
        assertEquals("androidplayer-smoke.mp4", r)
    }

    @Test
    fun `content uri resolves display name from lookup`() {
        var lookedUp = false
        val r = MediaTitleResolver.resolveWith(
            mediaId = "content://media/external/video/media/1000000058",
            preferredTitle = null,
            lookup = { lookedUp = true; "androidplayer-smoke.mp4" },
        )
        assertEquals("androidplayer-smoke.mp4", r)
        assertTrue(lookedUp)
    }

    @Test
    fun `content uri lookup returning null falls back to last segment`() {
        val r = MediaTitleResolver.resolveWith(
            mediaId = "content://media/external/video/media/1000000058",
            preferredTitle = null,
            lookup = { null },
        )
        assertEquals("1000000058", r)
    }

    @Test
    fun `content uri lookup returning blank falls back to last segment`() {
        val r = MediaTitleResolver.resolveWith(
            mediaId = "content://media/external/video/media/42",
            preferredTitle = null,
            lookup = { "   " },
        )
        assertEquals("42", r)
    }

    @Test
    fun `content uri lookup throwing falls back without crashing`() {
        val r = MediaTitleResolver.resolveWith(
            mediaId = "content://media/external/video/media/7",
            preferredTitle = null,
            lookup = { throw SecurityException("no permission") },
        )
        assertEquals("7", r)
    }

    @Test
    fun `non content media id does not invoke lookup`() {
        var called = false
        val r = MediaTitleResolver.resolveWith(
            mediaId = "https://example.com/videos/movie.mp4",
            preferredTitle = null,
            lookup = { called = true; "wrong.mp4" },
        )
        assertEquals("movie.mp4", r)
        assertFalse(called)
    }

    @Test
    fun `fallback strips query and fragment before taking last segment`() {
        assertEquals("movie.mp4", MediaTitleResolver.fallbackTitle("https://cdn.example/a/movie.mp4?token=1#t=2"))
        assertEquals("clip.mp4", MediaTitleResolver.fallbackTitle("https://cdn.example/clip.mp4#frag"))
        assertEquals("file.m3u8", MediaTitleResolver.fallbackTitle("https://cdn.example/live/file.m3u8?sign=abc"))
    }

    @Test
    fun `fallback returns whole input when it has no slash`() {
        assertEquals("v1", MediaTitleResolver.fallbackTitle("v1"))
        assertEquals("1000000058", MediaTitleResolver.fallbackTitle("content://media/external/video/media/1000000058"))
    }

    @Test
    fun `shouldLookupDisplayName only true for content scheme`() {
        assertTrue(MediaTitleResolver.shouldLookupDisplayName("content://media/external/video/media/1"))
        assertTrue(MediaTitleResolver.shouldLookupDisplayName("CONTENT://media/external/video/media/1"))
        assertFalse(MediaTitleResolver.shouldLookupDisplayName("https://example.com/v.mp4"))
        assertFalse(MediaTitleResolver.shouldLookupDisplayName("/sdcard/Movies/v.mp4"))
    }

    @Test
    fun `looksLikeNumericId detects legacy id titles only`() {
        assertTrue(MediaTitleResolver.looksLikeNumericId("1000000058"))
        assertTrue(MediaTitleResolver.looksLikeNumericId("42"))
        assertFalse(MediaTitleResolver.looksLikeNumericId("androidplayer-smoke.mp4"))
        assertFalse(MediaTitleResolver.looksLikeNumericId("v1"))
        assertFalse(MediaTitleResolver.looksLikeNumericId(""))
        assertFalse(MediaTitleResolver.looksLikeNumericId("   "))
    }
}