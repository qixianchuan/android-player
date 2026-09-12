package com.atomcode.androidplayer.preview

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * 进度条拖动抽帧器（R14，服务 V0.6 进度缩略图预览）。
 *
 * 查证结论（docs/learning/07 专题八）：Media3 1.4.1 无官方缩略图 API（jar 类清单证据），
 * 降级方案 = MediaMetadataRetriever 即时抽帧。
 *
 * 设计要点：
 * - **仅本地资源启用**（content:// / file://）：网络流 MMR 抽帧需 range 拉流，延迟不可控
 * - 单线程 executor 串行化 MMR 访问（MMR 非线程安全）；setDataSource 懒初始化（主线程零开销）
 * - **代数（generation）防过期**：拖动会连发请求，只接受最新一代的结果，旧帧丢弃
 * - API 分级：27+ 用 getScaledFrameAtTime（缩略图尺寸直接抽）；
 *   24~26 降级 getFrameAtTime + 手动缩放（OPTION_CLOSEST_SYNC，关键帧级精度，预览够用）
 */
class SeekFrameFetcher(context: Context) {

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var pendingUri: String? = null

    // 只在 executor 线程访问（MMR 非线程安全）
    private var retriever: MediaMetadataRetriever? = null
    private var retrieverUri: String? = null

    @Volatile
    private var generation = 0

    /** 当前媒体是否支持抽帧预览（bind 成功且未 release） */
    val isReady: Boolean
        get() = pendingUri != null

    /**
     * 绑定当前媒体。仅本地 scheme 返回 true（网络流不支持，UI 显示纯时间提示）。
     * 实际的 setDataSource 懒执行到首次抽帧（后台线程）。
     */
    fun bind(uri: String): Boolean {
        generation++
        scheduleRelease()
        val supported = uri.startsWith("content://") || uri.startsWith("file://")
        if (supported) pendingUri = uri
        return supported
    }

    /** 异步抽帧；结果回调主线程，过期请求（代数不匹配）静默丢弃 */
    fun fetch(positionMs: Long, onFrame: (Bitmap?) -> Unit) {
        val uri = pendingUri ?: return
        val gen = ++generation
        executor.execute {
            var r = retriever
            if (r == null || retrieverUri != uri) {
                runCatching { r?.release() }
                r = MediaMetadataRetriever().apply {
                    setDataSource(appContext, Uri.parse(uri))
                }
                retrieverUri = uri
                retriever = r
            }
            if (gen != generation) return@execute
            val frame = try {
                extractFrame(r!!, positionMs)
            } catch (_: Exception) {
                null
            }
            if (gen == generation) {
                mainHandler.post { onFrame(frame) }
            }
        }
    }

    /** 解绑当前媒体（切媒体 / 宿主销毁时调用） */
    fun release() {
        generation++
        pendingUri = null
        scheduleRelease()
    }

    private fun scheduleRelease() {
        executor.execute {
            runCatching { retriever?.release() }
            retriever = null
            retrieverUri = null
        }
    }

    private fun extractFrame(r: MediaMetadataRetriever, positionMs: Long): Bitmap? {
        val timeUs = positionMs * 1000
        val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
        } else {
            r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?.let { Bitmap.createScaledBitmap(it, 320, 180, true) }
        }
        return bmp
    }
}
