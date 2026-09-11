package com.atomcode.androidplayer.playback

import android.content.Context
import android.content.SharedPreferences

/**
 * 断点续播位置持久化（V0.4，专题依据 docs/learning/07 专题二）。
 *
 * 设计要点（07 专题二的坑清单）：
 * - 主键用 mediaId（业务标识），不用 URL——同一视频换清晰度 URL 会 miss
 * - 进度 >95% 或 <=0 视为看完/无效，删除记录
 * - 直播流（duration<=0）跳过记录
 * - 写入做防抖：同一 mediaId 值未变化不落盘
 *
 * V0.4 用 SharedPreferences（轻量）；记录量大后可迁 DataStore/Room。
 */
class PlaybackPositionStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("playback_positions", Context.MODE_PRIVATE)

    /** 播放历史条目（轮 C）：mediaId 保留原始值用于点选续播（哈希键不可逆） */
    data class HistoryEntry(
        val mediaId: String,
        val title: String,
        val positionMs: Long,
        val lastTs: Long, // 最后观看时间
    )

    /** 返回已保存的续播位置（毫秒），无记录返回 -1 */
    fun get(mediaId: String): Long =
        prefs.getLong(safeKey(mediaId), -1L).takeIf { it > 0 } ?: -1L

    /** positionMs<=0 或看完比例超阈值时删除记录；返回是否实际写入了新记录 */
    fun save(mediaId: String, positionMs: Long, durationMs: Long): Boolean {
        if (mediaId.isBlank()) return false
        if (durationMs <= 0L) return false // 直播流不记
        val key = safeKey(mediaId)
        if (positionMs <= 0L || positionMs * 100 >= durationMs * COMPLETION_PERCENT) {
            if (prefs.contains(key)) {
                prefs.edit().remove(key).remove("meta_" + key).apply()
            }
            return false
        }
        if (prefs.getLong(key, -1L) == positionMs) return false // 防抖：值未变不写
        prefs.edit().putLong(key, positionMs).apply()
        return true
    }

    /** 记录标题/最后观看时间（轮 C 播放历史用）；mediaId 存进 meta 供续播还原。
     *  不依赖 pos 是否已存在（首次观看也要进历史）；进度看完/清除时由 save/clear 同步删 meta */
    fun saveMeta(mediaId: String, title: String) {
        if (mediaId.isBlank()) return
        val key = safeKey(mediaId)
        prefs.edit()
            .putString("meta_" + key, "$mediaId|$title|${System.currentTimeMillis()}")
            .apply()
    }

    /** 全部历史（按最后观看时间倒序）；只含仍有断点的条目 */
    fun allHistory(): List<HistoryEntry> {
        val out = mutableListOf<HistoryEntry>()
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith("meta_") || value !is String) return@forEach
            val posKey = key.removePrefix("meta_")
            val pos = prefs.getLong(posKey, -1L)
            if (pos <= 0L) return@forEach
            // 分隔符 |：mediaId 与 title 理论上可含 |，故按第一个 | 与最后一个 | 切
            val first = value.indexOf('|')
            val last = value.lastIndexOf('|')
            if (first <= 0 || last <= first) return@forEach
            val mediaId = value.substring(0, first)
            val title = value.substring(first + 1, last)
            val ts = value.substring(last + 1).toLongOrNull() ?: 0L
            out.add(HistoryEntry(mediaId, title, pos, ts))
        }
        return out.sortedByDescending { it.lastTs }
    }

    fun clear(mediaId: String) {
        val key = safeKey(mediaId)
        prefs.edit().remove(key).remove("meta_" + key).apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    /**
     * mediaId 可能是任意字符串（content Uri / http URL），直接做 prefs key 不可靠，
     * 用其哈希的十六进制形式。哈希碰撞在本场景（同设备少量记录）可接受。
     */
    private fun safeKey(mediaId: String): String = "pos_" + Integer.toHexString(mediaId.hashCode())

    companion object {
        private const val COMPLETION_PERCENT = 95
    }
}
