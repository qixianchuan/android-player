package com.atomcode.androidplayer.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R53：FavoritesStore 脏数据容错（Robolectric，SharedPreferences 路径）。
 * 契约：单条脏记录只跳过该条；整体非法 JSON 备份原文后当空表，
 * 后续 add/remove 回写不得静默清空用户收藏现场。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FavoritesStoreTest {

    private lateinit var store: FavoritesStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        store = FavoritesStore(context)
    }

    private fun seed(raw: String) {
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("player_prefs", Context.MODE_PRIVATE)
            .edit().putString("favorites", raw).commit()
    }

    @Test
    fun `roundtrip add and all`() {
        store.add("v1", "标题一")
        store.add("v2", "标题二")
        assertEquals(listOf("v1", "v2"), store.all().map { it.mediaId })
        assertTrue(store.contains("v1"))
    }

    @Test
    fun `single corrupt entry is skipped but good entries survive`() {
        seed("""[{"id":"v1","title":"好的","ts":123},{"oops"""")
        val all = store.all()
        assertEquals(listOf("v1"), all.map { it.mediaId })
        assertEquals("好的", all[0].title)
    }

    @Test
    fun `corrupt json missing fields is skipped per entry`() {
        // 缺 ts 字段：整条跳过，不拖垮其他条目
        seed("""[{"id":"v1","title":"no-ts"},{"id":"v2","title":"ok","ts":9}]""")
        assertEquals(listOf("v2"), store.all().map { it.mediaId })
    }

    @Test
    fun `totally corrupt json falls back to empty and does not throw`() {
        seed("""not json at all""")
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `add after corrupt json keeps backup and writes fresh list`() {
        seed("""[broken""")
        assertTrue(store.all().isEmpty()) // 触发备份
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("player_prefs", Context.MODE_PRIVATE)
        assertTrue(prefs.getString("favorites_corrupt_backup", null)!!.contains("broken")) // 原文在场
        store.add("v1", "新收藏") // 回写：KEY 被覆盖，但备份保住现场
        assertEquals(listOf("v1"), store.all().map { it.mediaId })
    }
}
