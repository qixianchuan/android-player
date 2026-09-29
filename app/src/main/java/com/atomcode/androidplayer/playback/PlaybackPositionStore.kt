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
        // R63 C-8：改用「先除后乘」的无溢出判定。原先 `positionMs * 100 >= durationMs * 95`
        // 两边都乘常数——durationMs > Long.MAX_VALUE/95（≈9.67e16 ms ≈ 3000 万年）时
        // `durationMs * 95` 溢出为负，于是**恒判"看完"**并删掉断点。
        // 实际不可达（Media3 的 C.TIME_UNSET 已被各内核 coerceAtLeast(0) 归零），
        // 但直播流时长语义本就特殊，不该靠"反正到不了"来保证。
        // 无溢出等价变形：pos*100 >= dur*95 ⟺ pos >= ceil(dur*95/100)
        //                            = (dur/100)*95 + ceil((dur%100)*95/100)
        val threshold = (durationMs / 100) * COMPLETION_PERCENT +
            ((durationMs % 100) * COMPLETION_PERCENT + 99) / 100
        if (positionMs <= 0L || positionMs >= threshold) {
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
     *  编解码收口 HistoryMetaCodec（R33 纯函数化，纳入测试网） */
    fun saveMeta(mediaId: String, title: String) {
        if (mediaId.isBlank()) return
        val key = safeKey(mediaId)
        prefs.edit()
            .putString("meta_" + key, HistoryMetaCodec.encode(mediaId, title, System.currentTimeMillis()))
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
            val meta = HistoryMetaCodec.decode(value) ?: return@forEach
            out.add(HistoryEntry(meta.mediaId, meta.title, pos, meta.ts))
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
     * 用其哈希的十六进制形式（前缀 pos_ 避免与收藏等其他键冲突）。
     *
     * R63 C-9 决策：**维持 32 位 hashCode，不改**。理由与代价记在这里，避免下轮再当新问题提：
     * - **碰撞概率**：生日悖论下 2^32 桶的 50% 碰撞点约在 7.7 万条。本项目的媒体条目量
     *   （本地库 + 播放历史）远低于此，也没有批量导入 URL 的路径。
     * - **改用 SHA-1/MD5 的代价大于收益**：key 一变，**存量断点与历史全部读不到**
     *   （不迁移就是数据丢失，迁移则要写一次性双读 + 清理代码）。
     * - **真发生时用户可自愈**：从播放历史重新选中视频即可（meta 里存了完整 mediaId）。
     * - 若将来出现批量导入（触发条件：单次 > 1 万条 URL），正确做法是**换存储**
     *   （Room / SQLite）而不是换哈希函数 —— 那时 key 空间、前缀兼容、查询索引
     *   三个问题会一起出现，只换一个函数解决不了。
     */

    private fun safeKey(mediaId: String): String = "pos_" + Integer.toHexString(mediaId.hashCode())

    companion object {
        private const val COMPLETION_PERCENT = 95
    }
}
