package com.atomcode.androidplayer.playback

import androidx.media3.common.util.UnstableApi

/**
 * 离线路由判据（R62 E13：自 [OfflineFirstDataSource] 抽出为纯函数，纳入测试网）。
 *
 * 为什么这里曾经是零用例区：路由判据自 R13 起散在 open() 里，R52 出过 P0（scheme 白名单
 * 漏 content:// 致本地视频不可播），R55→R58 又两轮返工（目录前缀打捞 → 分片级精确匹配）。
 * 照 StreamTypes 的 R33 方法论抽纯函数：判据全部落到无 Android 依赖的决策表上，
 * Robolectric 都不用——回归只能靠用例拦，不能靠"看着像对"。
 */
@UnstableApi
internal object OfflineRouting {

    /** 路由结果：走哪条数据链 */
    enum class Chain {
        /** 已完整离线：downloadCache（断网可播，不走播放缓存） */
        OFFLINE,

        /** 网络流未命中离线：PlaybackCache 边播缓存链 */
        ONLINE,

        /** 非网络 scheme（content:// / file:// / asset / resource）：交回系统 DefaultDataSource */
        LOCAL,
    }

    /**
     * scheme 白名单：只有 http/https 才允许进 offline/online 两条链——
     * 两条链上游都是 DefaultHttpDataSource，对 content:// 会 new URL 抛
     * MalformedURLException（R52 P0 本体）。大小写不敏感（uri 规范化不可控）。
     */
    fun isNetworkScheme(scheme: String?): Boolean =
        when (scheme?.lowercase()) {
            "http", "https" -> true
            else -> false
        }

    /**
     * 完整路由决策。[isFragmentCached] 传查询闭包而非布尔：LOCAL 分支必须
     * **不调用**它——非网络 uri 不在 DownloadIndex 语义域内，白查一次 SQLite
     * 之外，更防未来有人给 LOCAL 也接缓存判断（R58 精确匹配只对网络流成立）。
     */
    fun route(scheme: String?, isFragmentCached: () -> Boolean): Chain = when {
        !isNetworkScheme(scheme) -> Chain.LOCAL
        isFragmentCached() -> Chain.OFFLINE
        else -> Chain.ONLINE
    }
}
