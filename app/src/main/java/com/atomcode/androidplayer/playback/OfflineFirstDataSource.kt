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

    /** 当前路由到的底层数据源，每次 [open] 重建、[close] 置空 */
    private var delegate: DataSource? = null

    /**
     * 已注册 listener 的注册表（**实例级**、跨 open/close 存活）。
     * 语义与依据见 [TransferListenerRegistry] 及下方 R63 C-10 改判说明。
     */
    private val listenerRegistry = TransferListenerRegistry()

    /**
     * R63 C-10 **改判（V-11 javap 实证后推翻原修法）**
     *
     * 原报告断言"`DataSource` 契约里 listener 是**本次 open 期间**的订阅，不是实例级订阅"，
     * 并据此在每次 `open()` 挂载后 `pendingListeners.clear()`。**这个前提是错的**，
     * 字节码证据（`media3-datasource-1.11.0`，`javap -p -c BaseDataSource`）：
     *
     * - `addTransferListener` 里有 `listeners.contains()` **去重**——去重这件事只在
     *   "listener 会在同一实例上被反复 add"的前提下才有意义，即 listener 是实例级。
     * - 字段 `listeners` 的全部引用点只有 6 处：构造、`addTransferListener`、
     *   `transferInitializing` / `transferStarted` / `bytesTransferred` / `transferEnded`。
     *   **`close()` 里一次都没有** —— close 不清 listener，等于官方明说它跨 open 存活。
     *
     * 于是原修法不是"修对"，而是**把 bug 换了个方向还更隐蔽**：
     * 第二次 `open()` 时 `pendingListeners` 已空 → 新 delegate 挂不上任何 listener →
     * seek / retry / 换源重开之后 `onBytesTransferred` **静默不再回调**，
     * 缓冲统计与进度估算失真，且**不报错、不崩、不掉日志**（最难查的一类）。
     *
     * 正确修法就是照抄框架语义：**listener 记在实例上，每次 open 新建 delegate 后全量重挂**。
     * 上游 `CacheDataSource` / `DefaultHttpDataSource` 都是 `BaseDataSource` 子类，
     * 其 `addTransferListener` 自带去重，所以重挂**不会**造成回调翻倍——
     * 原报告担心的"回调翻倍"恰恰被上游的 `contains()` 挡住了。
     *
     * 顺带把 V-11 一并答了：全 Media3 里**唯一**跨对象调用 `DataSource.getUri()` 的地方是
     * `CacheDataSource.openNextSource`，字节码先判 `isReadingFromUpstream()`、
     * 在 `upstreamDataSource.open()` **之后**才调 —— 所以本类在 open 前
     * `getUri()` 返回 null 是安全的，**V-11 不构成缺陷**。
     */
    override fun addTransferListener(transferListener: TransferListener) {
        listenerRegistry.add(transferListener)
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
        // 每次 open 换 delegate，故全量重挂（上游 addTransferListener 自带去重，安全）
        listenerRegistry.attachTo(ds)
        delegate = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate?.read(buffer, offset, length) ?: androidx.media3.common.C.RESULT_END_OF_INPUT

    /**
     * 返回底层 delegate 当前的 uri。**open 之前返回 null 是安全的**（R63 V-11 实证）：
     * Media3 全仓唯一跨对象调用 `DataSource.getUri()` 的地方是
     * `CacheDataSource.openNextSource`，它在 `isReadingFromUpstream()` 为真、
     * 即上游已 `open()` 之后才取。
     */
    override fun getUri(): android.net.Uri? = delegate?.uri

    override fun getResponseHeaders(): MutableMap<String, MutableList<String>> =
        delegate?.responseHeaders ?: mutableMapOf()

    /**
     * 只关 delegate，**不清 [listenerRegistry]** —— listener 是实例级订阅，
     * 与 `BaseDataSource.close()` 行为一致；清掉会让 seek/retry 重开后回调静默失效。
     */
    override fun close() {
        delegate?.close()
        delegate = null
    }
}
