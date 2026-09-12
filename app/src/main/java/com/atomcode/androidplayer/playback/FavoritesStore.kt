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
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Favorite(o.getString("id"), o.getString("title"), o.getLong("ts"))
            }
        }.getOrDefault(emptyList())
    }

    fun contains(mediaId: String): Boolean = all().any { it.mediaId == mediaId }

    fun add(mediaId: String, title: String) {
        if (contains(mediaId)) return
        save(all() + Favorite(mediaId, title, System.currentTimeMillis()))
    }

    fun remove(mediaId: String) {
        save(all().filter { it.mediaId != mediaId })
    }

    private fun save(list: List<Favorite>) {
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
    }
}
