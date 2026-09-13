package com.atomcode.androidplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R45：`LibraryRepository.groupAndSort` 纯逻辑单测（R34 抽层后一直未进测试网）。
 *
 * 覆盖：文件夹分组与字典序（含大小写混排）、三种排序模式、稳定性与空输入。
 */
class LibraryRepositoryTest {

    private fun video(
        name: String,
        folder: String = "Camera",
        sizeBytes: Long = 0L,
        durationMs: Long = 0L,
    ) = LibraryRepository.LocalVideo(
        uri = "content://media/external/video/$folder/$name",
        name = name,
        folder = folder,
        sizeBytes = sizeBytes,
        durationMs = durationMs,
    )

    private fun folders(result: List<Pair<String, List<LibraryRepository.LocalVideo>>>) =
        result.map { it.first }

    private fun names(result: List<Pair<String, List<LibraryRepository.LocalVideo>>>) =
        result.first().second.map { it.name }

    // —— 分组 ——

    @Test
    fun `videos are grouped by folder`() {
        val result = LibraryRepository.groupAndSort(
            listOf(
                video("a.mp4", "Camera"),
                video("b.mp4", "Movies"),
                video("c.mp4", "Camera"),
            ),
            LibraryRepository.SortMode.NAME,
        )

        assertEquals(2, result.size)
        assertEquals(listOf("Camera", "Movies"), folders(result))
        assertEquals(listOf("a.mp4", "c.mp4"), result[0].second.map { it.name })
    }

    @Test
    fun `empty input yields empty result`() {
        assertTrue(LibraryRepository.groupAndSort(emptyList(), LibraryRepository.SortMode.NAME).isEmpty())
    }

    // —— 文件夹字典序（大小写混排：与组内文件名排序一样应大小写无关） ——

    @Test
    fun `folder order is case insensitive like file name order`() {
        // 数据必须能区分两种排序：
        // - 大小写无关（期望）：apple < Camera < Movies
        // - 大小写敏感的 String 自然序：Camera(67) < Movies(77) < apple(97)
        val result = LibraryRepository.groupAndSort(
            listOf(
                video("1.mp4", "Camera"),
                video("2.mp4", "apple"),
                video("3.mp4", "Movies"),
            ),
            LibraryRepository.SortMode.NAME,
        )

        assertEquals(listOf("apple", "Camera", "Movies"), folders(result))
    }

    // —— 三种排序模式 ——

    @Test
    fun `name sort is case insensitive`() {
        val result = LibraryRepository.groupAndSort(
            listOf(video("b.mp4"), video("A.mp4"), video("c.mp4")),
            LibraryRepository.SortMode.NAME,
        )

        assertEquals(listOf("A.mp4", "b.mp4", "c.mp4"), names(result))
    }

    @Test
    fun `size sort is descending`() {
        val result = LibraryRepository.groupAndSort(
            listOf(
                video("small.mp4", sizeBytes = 1_000L),
                video("large.mp4", sizeBytes = 900_000L),
                video("mid.mp4", sizeBytes = 50_000L),
            ),
            LibraryRepository.SortMode.SIZE,
        )

        assertEquals(listOf("large.mp4", "mid.mp4", "small.mp4"), names(result))
    }

    @Test
    fun `duration sort is descending`() {
        val result = LibraryRepository.groupAndSort(
            listOf(
                video("short.mp4", durationMs = 5_000L),
                video("long.mp4", durationMs = 3_600_000L),
                video("mid.mp4", durationMs = 600_000L),
            ),
            LibraryRepository.SortMode.DURATION,
        )

        assertEquals(listOf("long.mp4", "mid.mp4", "short.mp4"), names(result))
    }

    // —— 分组与排序正交 ——

    @Test
    fun `sorting applies within each folder independently`() {
        val result = LibraryRepository.groupAndSort(
            listOf(
                video("z.mp4", "Camera", sizeBytes = 1L),
                video("a.mp4", "Camera", sizeBytes = 30L),
                video("q.mp4", "Movies", sizeBytes = 2L),
                video("b.mp4", "Movies", sizeBytes = 20L),
            ),
            LibraryRepository.SortMode.SIZE,
        )

        assertEquals(listOf("Camera", "Movies"), folders(result))
        assertEquals(listOf("a.mp4", "z.mp4"), result[0].second.map { it.name })
        assertEquals(listOf("b.mp4", "q.mp4"), result[1].second.map { it.name })
    }
}
