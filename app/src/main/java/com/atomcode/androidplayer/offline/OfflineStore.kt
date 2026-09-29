package com.atomcode.androidplayer.offline

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.datasource.DefaultHttpDataSource
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * 离线下载应用级单例（R13，服务 V0.6 离线下载）：
 * - downloadCache 与播放边播缓存（PlaybackCache）物理分离：下载内容不能被
 *   播放缓存的 LRU 256MB 驱逐策略清掉（SimpleCache 单目录单实例，故独立目录独立实例）
 * - DownloadManager 官方模型：任务持久化在 DownloadIndex（SQLite），进程死后可恢复
 * - title 存入 DownloadRequest.data（UTF-8 bytes），UI 直接读出免查 MediaStore
 * - R55：LRU(2GB) → NoOpCacheEvictor——LRU 会静默逐出已完成下载（与 DownloadIndex 的
 *   COMPLETED 状态脱节，表现为离线起播卡缓冲且不自愈）；目录 cacheDir → filesDir，
 *   避免系统"清除缓存"连带删除用户主动下载的内容
 */
@UnstableApi
object OfflineStore {

    @Volatile
    private var dbProvider: StandaloneDatabaseProvider? = null

    @Volatile
    private var downloadCache: SimpleCache? = null

    @Volatile
    private var manager: DownloadManager? = null

    private fun getDbProvider(context: Context): StandaloneDatabaseProvider {
        dbProvider?.let { return it }
        synchronized(this) {
            dbProvider?.let { return it }
            val created = StandaloneDatabaseProvider(context.applicationContext)
            dbProvider = created
            return created
        }
    }

    fun downloadCache(context: Context): SimpleCache {
        downloadCache?.let { return it }
        synchronized(this) {
            downloadCache?.let { return it }
            // R55：filesDir（用户主动下载的内容不随"清除缓存"消失）+ NoOp（永不自动驱逐）
            val dir = File(context.filesDir, "download_cache")
            val created = SimpleCache(
                dir,
                NoOpCacheEvictor(),
                getDbProvider(context),
            )
            downloadCache = created
            return created
        }
    }

    fun downloadManager(context: Context): DownloadManager {
        manager?.let { return it }
        synchronized(this) {
            manager?.let { return it }
            val app = context.applicationContext
            val created = DownloadManager(
                app,
                getDbProvider(app),
                downloadCache(app),
                // 下载器的上游用裸 HTTP 栈（写入 cache 由 DownloadManager 内部处理，不嵌播放缓存）
                DefaultHttpDataSource.Factory(),
                Executors.newFixedThreadPool(3),
            )
            manager = created
            return created
        }
    }

    /**
     * 全量任务快照（任意状态）。
     *
     * R63 F-17：**在调用线程同步执行**。底层 DefaultDownloadIndex 用
     * FrameworkSQLiteOpenHelper，`getDownloads()` 是同步磁盘 I/O；调用方是 Activity 的
     * 下载列表对话框/按钮 → 主线程 jank（StrictMode 下会报）。
     * 修法是让 UI 侧别在主线程调（见 notes/r63 的后续项）——这里先把契约写清楚，
     * 避免下一个调用方以为它是"轻量查询"。要彻底修需引入后台协程 + 状态回传，
     * 属于 UI 层改造，不混在本批纯数据层对齐里。
     */
    fun downloads(context: Context): List<Download> = try {
        downloadManager(context).downloadIndex.getDownloads().use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.download)
            }
        }
    } catch (_: IOException) {
        emptyList()
    }

    /** 指定 id 的任务（无则 null）。同 [downloads]：同步磁盘 I/O，勿在主线程调 */
    fun download(context: Context, id: String): Download? = try {
        downloadManager(context).downloadIndex.getDownload(id)
    } catch (_: IOException) {
        null
    }

    /**
     * 分片级精确路由（R58，替代 R55 的目录前缀打捞）：
     * 只认"离线缓存里确有该 uri 的字节"。
     *
     * 为什么废弃打捞（二审发现）：打捞的前提是"分片 uri 与缓存 key 不同"——
     * 若真不同，路由到 offline 链后 CacheDataSource 内部同样 miss → 回源并把
     * 外来分片写进 download_cache，成为无任务元数据的孤儿字节（NoOp 永不驱逐、
     * 删任务清不掉，磁盘慢性泄漏）；若 key 相同，精确匹配本就命中，打捞多余。
     * 两头不讨好 → 路由只走精确匹配；"key 形态不一致"若真机验证出现，
     * 正解是对齐 DownloadRequest.customCacheKey，而不是前缀启发式。
     * （HLS 下载器会把 manifest 与分片按原 uri 缓存，精确匹配可覆盖全链——
     * 真机验证项：下载后断网播放，确认 manifest/分片两级 key 命中。）
     */
    fun isFragmentCached(context: Context, uri: String): Boolean = try {
        val cache = downloadCache(context)
        // R63 F-9：改用 SimpleCache 的点查 API，不用 getKeys()。
        // javap 实测 1.11.0：getKeys() 的实现是
        //     synchronized (lock) { checkInitialization(); return new HashSet<>(contentIndex.getKeys()); }
        // ——**全量拷贝 key 集合**。而本方法被 OfflineFirstDataSourceFactory 在每次
        // DataSource.open() 时调用：HLS 拉一个 3000 分片的列表 = 3000 次 open()
        // = 3000 次全量 HashSet 构造，累计 O(N²) 分配；且它 synchronized，
        // 与 DownloadManager 的写入线程争同一个 monitor（边下载边播互相拖慢）。
        //
        // isCached 没有单参重载（javap：只有 isCached(String, long, long)），
        // 字节码是 `contentIndex.get(key) != null && getCachedBytesLength(pos,len) >= len`。
        // 传 length = -1 时 getCachedBytesLength 返回全量字节数、`>= -1` 恒真，
        // 等价于纯 O(1) 点查"key 在不在索引里"；再叠加下面的 getCachedBytes > 0
        // 过滤掉"key 在但零字节"，语义与原来的 getKeys().contains(...) && ... 完全等价。
        cache.isCached(uri, 0L, -1L) && cache.getCachedBytes(uri, 0L, -1L) > 0L
    } catch (_: Exception) {
        false
    }

    fun titleOf(download: Download): String =
        download.request.data?.toString(Charsets.UTF_8)
            ?: download.request.uri.toString()

    /** 组装下载请求（id = uri 本身，与断点续播 mediaId 主键约定一致） */
    fun buildRequest(uri: String, title: String): DownloadRequest =
        DownloadRequest.Builder(uri, android.net.Uri.parse(uri))
            .setData(title.toByteArray(Charsets.UTF_8))
            .build()
}
