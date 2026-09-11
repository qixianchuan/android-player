package com.atomcode.androidplayer.playback

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * 应用级缓存单例（V0.5，依据 docs/learning/01 R4 小结）：
 * - SimpleCache 必须是应用级单例（同一目录只允许一个实例，R4 关键约束）
 * - LeastRecentlyUsedCacheEvictor 限量驱逐 → "边播边缓存"语义
 * - 挂载位置在 DataSource 层而非播放器层，对上层业务透明
 */
@UnstableApi
object PlaybackCache {

    private const val MAX_CACHE_BYTES = 256L * 1024 * 1024 // 256MB

    @Volatile
    private var cache: SimpleCache? = null

    fun get(context: Context): SimpleCache {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val dir = File(context.cacheDir, "playback_cache")
            val evictor: CacheEvictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
            val created = SimpleCache(dir, evictor)
            cache = created
            return created
        }
    }

    /** 释放全部缓存（服务销毁时可选调用；SimpleCache 会被 DataSource 引用，谨慎） */
    fun release() {
        synchronized(this) {
            cache?.release()
            cache = null
        }
    }

    /** 已用缓存大小（字节，SimpleCache.getCacheSpace 增量记账）——轮 D 缓存管理展示用 */
    fun currentSizeBytes(): Long = cache?.cacheSpace ?: 0L

    /** 清空全部缓存数据（保留 SimpleCache 实例本身，DataSource 仍持有引用） */
    fun clearAll() {
        val c = cache ?: return
        // Media3 无 clear()：逐 key removeResource（先拷贝避免遍历时修改）
        c.keys.toList().forEach { c.removeResource(it) }
    }

    /** 生成带缓存的 DataSource.Factory；上游用默认 HTTP 栈（R4：HTTP 栈可替换） */
    @UnstableApi
    fun cacheDataSourceFactory(context: Context): androidx.media3.datasource.DataSource.Factory =
        CacheDataSource.Factory()
            .setCache(get(context))
            .setUpstreamDataSourceFactory(
                androidx.media3.datasource.DefaultHttpDataSource.Factory()
            )
}
