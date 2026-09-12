package com.atomcode.androidplayer.util

import androidx.media3.common.MimeTypes

/**
 * 流类型识别（R33 自 MainActivity.guessMime 抽出为纯函数以纳入测试网）。
 * 规则（docs/learning/01）：M3U8→HLS / MPD→DASH / 其余 null（交给 Media3 按 URI 探测，MP4 直链够用）。
 */
object StreamTypes {

    const val MIME_HLS = "application/x-mpegURL"
    const val MIME_DASH = "application/dash+xml"

    /** 按扩展名（剥离 query 与 fragment，忽略大小写）推断流 MIME；无法识别返回 null */
    fun guessMime(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") -> MIME_HLS
            path.endsWith(".mpd") -> MIME_DASH
            else -> null
        }
    }

    /** 字幕 MIME 推断（自 MainActivity.resolveSubtitleMime 抽出）：
     *  系统对 .srt 常返回 text/plain（Media3 无法按字幕解析），按扩展名兜底 */
    fun guessSubtitleMime(fileName: String?, systemMime: String?): String {
        if (systemMime != null && systemMime != "text/plain") return systemMime
        return when (fileName?.substringAfterLast('.', "")?.lowercase()) {
            "vtt", "webvtt" -> MimeTypes.TEXT_VTT
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }
}
