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

    /** 全量任务快照（任意状态） */
    fun downloads(context: Context): List<Download> = try {
        downloadManager(context).downloadIndex.getDownloads().use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.download)
            }
        }
    } catch (_: IOException) {
        emptyList()
    }

    /** 指定 id 的任务（无则 null） */
    fun download(context: Context, id: String): Download? = try {
        downloadManager(context).downloadIndex.getDownload(id)
    } catch (_: IOException) {
        null
    }

    /**
     * 是否已完整离线（RoutingDataSource 的路由依据）。
     * R55：除 DownloadIndex 的 COMPLETED 状态外，再复核缓存里确有该 id 的字节——
     * 旧目录被系统清理/用户手删后 Index 仍标 COMPLETED，误路由会卡缓冲且不自愈。
     */
    fun isCompleted(context: Context, id: String): Boolean {
        val download = download(context, id) ?: return false
        if (download.state != Download.STATE_COMPLETED) return false
        val cache = downloadCache(context)
        return cache.getKeys().contains(id) && cache.getCachedBytes(id, 0L, -1L) > 0L
    }

    /**
     * R55：自适应流（HLS/DASH）的路由判定——播放时 open 的是**分片/子播放列表 uri**，
     * 与下载 id（顶层 manifest uri）恒不相等，精确匹配永远 miss → 离线路由对自适应流失效。
     * 修法：精确匹配之外，按"同目录前缀"打捞——顶层 manifest 与其分片共享目录前缀
     * （https://host/path/master.m3u8 与 https://host/path/seg1.ts）。
     * 启发式折中：分片在别的目录/域名（极端 CDN 拓扑）仍 miss，此时走在线链不致故障；
     * 任务数是用户量级（个位数），逐条扫描成本可忽略。
     */
    fun isCompletedForStream(context: Context, uri: String): Boolean {
        if (isCompleted(context, uri)) return true
        val base = uri.substringBeforeLast('/')
        if (base == uri) return false // 无路径分隔（裸域名）没有目录语义
        return downloads(context).any { d ->
            d.state == Download.STATE_COMPLETED &&
                d.request.uri.toString().substringBeforeLast('/') == base &&
                isCompleted(context, d.request.uri.toString())
        }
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
