package com.atomcode.androidplayer.playback

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import com.atomcode.androidplayer.offline.OfflineStore

/**
 * 离线优先路由 DataSource（R13）：
 * open() 时才拿到 uri——按 **离线缓存里是否确有该 uri 的字节** 决定数据源（判据见 [OfflineRouting]）：
 * - 有字节 → 走 downloadCache（断网可播，不走播放缓存）
 * - 无字节 → 走既有播放边播缓存链（PlaybackCache：SimpleCache 256MB LRU + HTTP 上游）
 *
 * 官方 demo 同款"playback 路由"思路：对上层 MediaSourceFactory 完全透明，
 * 播放离线内容与播网络内容在业务层无差别。
 *
 * ## R63 F-10：KDoc 与实现的历史漂移（已纠正）
 * 本段原文写的是"按 DownloadIndex 查询该资源是否已**完整离线**（`STATE_COMPLETED`）"——
 * **实现从来不是这样**。R58 把 R55 的目录前缀打捞换成 `OfflineStore.isFragmentCached`
 * 的分片级精确匹配后，路由**完全不查 DownloadIndex**，纯按"缓存里有没有这个 key 的字节"判定；
 * `DownloadIndex` 的 `STATE_COMPLETED` 在**全仓零使用**（grep 无任何命中）。
 *
 * 这个漂移比看起来重要，因为"OFFLINE 链 = 已完整离线"是一个很容易被后续改动依赖的不变量，
 * 而实际语义是"**尽力而为的本地优先 + 缺分片回源**"：
 * 一个下到一半就 FAILED 的文件仍走 OFFLINE 链，CacheDataSource 读到缺口后回源，
 * 并因 `cacheIsReadOnly=false` 把补到的网络字节写回 download_cache（同 key 同任务，
 * 不构成跨任务污染，任务删除时也会被清）——所以**不产生数据损坏或下载丢失**，
 * 但任何据此假设"进了 OFFLINE 链就一定完整"的改动都会踩。
 * 故把真实语义写在这里，取代那段已不成立的 R13 设计描述。
 */
@UnstableApi
class OfflineFirstDataSourceFactory(private val context: Context) : DataSource.Factory {

    override fun createDataSource(): DataSource = OfflineFirstDataSource(context)
}

@UnstableApi
private class OfflineFirstDataSource(context: Context) : DataSource {

    private val appContext = context.applicationContext

    // 两条数据链均含 HTTP 上游（离线内容命中缓存时上游不会被读到）
    private val offlineFactory: DataSource.Factory = CacheDataSource.Factory()
        .setCache(OfflineStore.downloadCache(context))
        .setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory())

    private val onlineFactory: DataSource.Factory = PlaybackCache.cacheDataSourceFactory(context)

    private val pendingListeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        // DataSource 约定：open 前调用；delegate 尚未创建，暂存待路由后补挂
        pendingListeners.add(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        // R62 E13：路由判据抽到 OfflineRouting（纯函数、已入测试网）。语义不变：
        // 只对网络流（http/https）做"离线优先 + 边播缓存"路由。其余 scheme（content:// / file://
        // / asset / resource）必须交回系统 DefaultDataSource：本工厂是经 setDataSourceFactory
        // 整体替换基础工厂装上的，offline/online 两条链上游都是 DefaultHttpDataSource，
        // 对 content:// 会 new URL 抛 MalformedURLException → 本地视频/外挂字幕直接不可播。
        // R58 分片级精确路由（替代 R55 目录前缀打捞，消除跨任务缓存污染——
        // 论证见 OfflineStore.isFragmentCached 注释）。HLS 下载器按原 uri 缓存
        // manifest 与分片，精确匹配可覆盖全链；未命中一律走在线链，不产生孤儿字节
        val chain = OfflineRouting.route(dataSpec.uri.scheme) {
            OfflineStore.isFragmentCached(appContext, dataSpec.uri.toString())
        }
        val ds = when (chain) {
            OfflineRouting.Chain.OFFLINE -> offlineFactory.createDataSource()
            OfflineRouting.Chain.ONLINE -> onlineFactory.createDataSource()
            OfflineRouting.Chain.LOCAL -> DefaultDataSource.Factory(appContext).createDataSource()
        }
            pendingListeners.forEach { ds.addTransferListener(it) }
            // R63 C-10：挂载后立即清空。DataSource 契约里 listener 是"**本次 open 期间**"
            // 的订阅，不是实例级订阅；而本列表原先只增不清，于是同一实例被重复 open
            // （Media3 对 seek/retry 允许这样做）时，**累积的全部 listener** 会被挂到新 delegate
            // 两次、三 次 → onBytesTransferred 回调翻倍，进度与缓冲统计失真。
            pendingListeners.clear()
            delegate = ds
            return ds.open(dataSpec)
        }


    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate?.read(buffer, offset, length) ?: androidx.media3.common.C.RESULT_END_OF_INPUT

    override fun getUri(): android.net.Uri? = delegate?.uri

    override fun getResponseHeaders(): MutableMap<String, MutableList<String>> =
        delegate?.responseHeaders ?: mutableMapOf()

    override fun close() {
        delegate?.close()
        delegate = null
        // R63 C-10：close 也要清（契约上 close 后实例不可再用，但清掉可防"重开后
        // 把上一轮残留的 listener 挂到新 delegate"）
        pendingListeners.clear()
    }
}
