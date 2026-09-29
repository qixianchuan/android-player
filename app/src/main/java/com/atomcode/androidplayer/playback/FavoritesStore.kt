package com.atomcode.androidplayer.playback

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 收藏存储（R20，服务 V0.8 内容生态）：
 * - SharedPreferences + JSON（收藏量级小、结构简单，DataStore/DB 收益不匹配——取舍记 07 专题十三）
 * - 有序（收藏时间正序追加），去重以 mediaId 为键（与断点续播主键约定一致）
 */
class FavoritesStore(context: Context) {

    data class Favorite(val mediaId: String, val title: String, val ts: Long)

    private val prefs =
        context.applicationContext.getSharedPreferences("player_prefs", Context.MODE_PRIVATE)

    fun all(): List<Favorite> {
        val json = prefs.getString(KEY, null) ?: return emptyList()
        return parse(json)
    }

    /** R53：逐条容错——一条脏记录只跳过该条，不再让整表当空；整体非法时按对象粒度打捞。
     *
     *  R63 C-11：**纯读，不再有写副作用**。原实现在这里 `prefs.edit().putString(BACKUP_KEY, ...)`，
     *  而 `parse` 是 `all()` 的实现、`all()` 又是公开读接口并被 `contains()` → `add()` 调用，
     *  于是**一次 add 触发两次备份写盘**（R53 的备份防丢逻辑本身是对的，错在放在读路径上）。
     *  备份已移到写路径 [ensureBackupOnce]。
     */
    private fun parse(json: String): List<Favorite> {
        // 第一层：严格解析（org.json 对整个数组做校验，一个坏元素毒化全表）
        val strict = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i -> entry(arr.optJSONObject(i)) }
        }
        if (strict.isSuccess) return strict.getOrThrow()

        // 第二层：整体非法（截断/损坏）——按顶层 {…} 对象粒度打捞，
        // 坏对象各自跳过（字符串含 `}` 的极端记录会打捞失败跳过，可接受的折中）
        return Regex("""\{[^{}]*\}""").findAll(json).mapNotNull { m -> entry(JSONObject(m.value)) }.toList()
    }

    /**
     * R63 C-11：**写路径**的原文备份（取代原先在 [parse] 里的备份）。
     *
     * 为什么要移到写路径：备份的唯一意义是"后续 add/remove 会回写 KEY，
     * 没有这份备份用户的收藏现场就真丢了"——也就是说**它只在即将写之前才有意义**。
     * 放在读路径上不仅多写盘（一次 add 触发两次），还让"读"这个动作有了不可预期的副作用。
     *
     * 只在原文**确实非法且尚未备份过同一份原文**时才写，避免每次操作都追加一次。
     */
    private fun ensureBackupOnce() {
        val current = prefs.getString(KEY, null) ?: return
        if (prefs.getString(BACKUP_KEY, null) == current) return // 同一份原文已备份
        val strict = runCatching { JSONArray(current); true }.getOrDefault(false)
        if (strict) return // 原文合法，无需备份
        prefs.edit().putString(BACKUP_KEY, current).apply()
    }

    /** 单条记录解析：字段缺失/类型不符返回 null 跳过 */
    private fun entry(o: JSONObject?): Favorite? = runCatching {
        Favorite(o!!.getString("id"), o.getString("title"), o.getLong("ts"))
    }.getOrNull()

    fun contains(mediaId: String): Boolean = all().any { it.mediaId == mediaId }

    fun add(mediaId: String, title: String) {
        if (contains(mediaId)) return
        save(all() + Favorite(mediaId, title, System.currentTimeMillis()))
    }

    fun remove(mediaId: String) {
        save(all().filter { it.mediaId != mediaId })
    }

    private fun save(list: List<Favorite>) {
        ensureBackupOnce() // R63 C-11：写前备份（R53 的防丢逻辑，位置从读路径挪到这里）
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.mediaId)
                    .put("title", it.title)
                    .put("ts", it.ts)
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "favorites"

        /** R53：整体解析失败时的原文备份位（独立 key，防止回写覆盖前丢失现场） */
        const val BACKUP_KEY = "favorites_corrupt_backup"
    }
}
