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
     *  系统对 .srt 常返回 text/plain（Media3 无法按字幕解析），按扩展名兜底。
     *  R57：systemMime 先剥参数（`; charset=…`），否则带参数的 text/plain 漏过兜底；
     *  未知扩展名返回 null 交上层判定，不再一律当 SRT（.ass/.ssa 会被错误解析成乱码字幕） */
    fun guessSubtitleMime(fileName: String?, systemMime: String?): String? {
        val effective = systemMime?.substringBefore(';')?.trim()
        if (effective != null && effective != "text/plain") return systemMime
        return when (fileName?.substringAfterLast('.', "")?.lowercase()) {
            "vtt", "webvtt" -> MimeTypes.TEXT_VTT
            "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
            else -> null
        }
    }
}
