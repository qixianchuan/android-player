package com.atomcode.androidplayer.playback

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R62（E13）：离线路由判据纯逻辑单测——本区曾是"风险最高、用例为零"的错配点
 * （R52 P0 + R55→R58 两轮返工），判据抽出 OfflineRouting 后照 StreamTypes 的
 * R33 方法论补决策表用例，无需 Robolectric。
 */
@OptIn(UnstableApi::class)
class OfflineRoutingTest {

    // —— scheme 白名单（R52 P0 回归面：漏 content:// → 本地视频不可播） ——

    @Test
    fun `http and https are network`() {
        assertTrue(OfflineRouting.isNetworkScheme("http"))
        assertTrue(OfflineRouting.isNetworkScheme("https"))
    }

    @Test
    fun `scheme match is case insensitive`() {
        // uri 规范化不可控，HTTP:// 同样必须识别为网络流（走在线链而非误判 LOCAL）
        assertTrue(OfflineRouting.isNetworkScheme("HTTP"))
        assertTrue(OfflineRouting.isNetworkScheme("HtTpS"))
    }

    @Test
    fun `local schemes and null are not network`() {
        // content:// 是 R52 的案发 scheme；file/asset/resource 同理必须交回系统链
        for (scheme in listOf("content", "file", "asset", "resource", "rtsp", "")) {
            assertFalse("scheme=$scheme 不得判为网络流", OfflineRouting.isNetworkScheme(scheme))
        }
        assertFalse(OfflineRouting.isNetworkScheme(null))
    }

    // —— 完整路由决策表 ——

    @Test
    fun `network stream with cached fragment routes to offline chain`() {
        assertEquals(
            OfflineRouting.Chain.OFFLINE,
            OfflineRouting.route("https") { true },
        )
    }

    @Test
    fun `network stream without cache routes to online chain`() {
        assertEquals(
            OfflineRouting.Chain.ONLINE,
            OfflineRouting.route("http") { false },
        )
    }

    @Test
    fun `local scheme routes to local chain regardless of cache`() {
        // 反事实守卫：即便缓存查询返回 true（脏索引里 content uri 恰好有记录），
        // 非网络 scheme 也必须走 LOCAL——downloadCache 链上游是 DefaultHttpDataSource
        assertEquals(
            OfflineRouting.Chain.LOCAL,
            OfflineRouting.route("content") { true },
        )
    }

    @Test
    fun `local scheme never invokes cache lookup`() {
        // 惰性守卫：route 对 LOCAL 不得调用查询闭包（白查 SQLite 之外，
        // 防未来有人给 LOCAL 也接缓存判断——R58 精确匹配只对网络流成立）
        var called = false
        OfflineRouting.route("file") { called = true; false }
        assertFalse("LOCAL 分支不得触发缓存查询", called)
    }

    @Test
    fun `network scheme invokes cache lookup exactly once`() {
        var calls = 0
        OfflineRouting.route("https") { calls++; true }
        assertEquals(1, calls)
    }
}
