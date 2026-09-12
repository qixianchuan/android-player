package com.atomcode.androidplayer.playback

/**
 * 播放历史 meta 编解码（R33 自 PlaybackPositionStore 抽出为纯函数以纳入测试网）。
 *
 * meta 格式：`mediaId|title|ts`。mediaId 与 title 理论上可含 `|`，
 * 故按第一个 `|` 与最后一个 `|` 切分（mediaId 不含 `|` 的前提由调用方保证——
 * mediaId 是 URL/Uri，title 取自 URI 末段或文件名）。
 */
object HistoryMetaCodec {

    data class MetaEntry(val mediaId: String, val title: String, val ts: Long)

    fun encode(mediaId: String, title: String, ts: Long): String = "$mediaId|$title|$ts"

    /** 解码；格式非法（无分隔符/字段缺失/ts 非数字）返回 null */
    fun decode(raw: String): MetaEntry? {
        val first = raw.indexOf('|')
        val last = raw.lastIndexOf('|')
        if (first <= 0 || last <= first) return null
        val mediaId = raw.substring(0, first)
        val title = raw.substring(first + 1, last)
        val ts = raw.substring(last + 1).toLongOrNull() ?: return null
        return MetaEntry(mediaId, title, ts)
    }
}
