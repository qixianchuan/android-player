package com.atomcode.androidplayer.offline

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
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
 */
@UnstableApi
object OfflineStore {

    private const val MAX_DOWNLOAD_CACHE_BYTES = 2L * 1024 * 1024 * 1024 // 2GB，下载内容大且不该被驱逐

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
            val dir = File(context.cacheDir, "download_cache")
            val created = SimpleCache(
                dir,
                LeastRecentlyUsedCacheEvictor(MAX_DOWNLOAD_CACHE_BYTES),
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

    /** 是否已完整离线（RoutingDataSource 的路由依据） */
    fun isCompleted(context: Context, id: String): Boolean =
        download(context, id)?.state == Download.STATE_COMPLETED

    fun titleOf(download: Download): String =
        download.request.data?.toString(Charsets.UTF_8)
            ?: download.request.uri.toString()

    /** 组装下载请求（id = uri 本身，与断点续播 mediaId 主键约定一致） */
    fun buildRequest(uri: String, title: String): DownloadRequest =
        DownloadRequest.Builder(uri, android.net.Uri.parse(uri))
            .setData(title.toByteArray(Charsets.UTF_8))
            .build()
}
