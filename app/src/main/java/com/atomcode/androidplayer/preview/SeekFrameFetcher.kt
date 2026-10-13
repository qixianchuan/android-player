package com.atomcode.androidplayer.preview

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.inspector.frame.FrameExtractor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 进度条拖动抽帧器（R14，服务 V0.6 进度缩略图预览；R32a 升级闭环网络流）。
 *
 * 查证结论演进：
 * - R14 时（media3 1.4.1）无官方缩略图 API，降级方案 = MediaMetadataRetriever 即时抽帧，仅本地资源
 * - R32a（media3 1.11.0）官方 `media3-inspector-frame` FrameExtractor 落地，网络流抽帧闭环：
 *   本地仍走 MMR（快、零解码管线开销），网络流走 FrameExtractor（exoplayer 管线，支持 HLS/DASH）
 *
 * 共同设计要点：
 * - 单线程 executor 串行化（MMR 非线程安全；FrameExtractor 单实例也要求单线程访问）
 * - **代数（generation）防过期**：拖动连发请求，只接受最新一代的结果
 * - 精度取舍：CLOSEST_SYNC 关键帧级（预览够用，官方性能指南同样建议非精确时用 CLOSEST_SYNC）
 */
@UnstableApi
class SeekFrameFetcher(context: Context) {

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var pendingUri: String? = null

    // 只在 executor 线程访问（MMR 非线程安全）
    private var retriever: MediaMetadataRetriever? = null
    private var retrieverUri: String? = null

    // 网络流抽帧器（R32a 官方 media3-inspector-frame），同样只在 executor 线程访问
    private var extractor: FrameExtractor? = null
    private var extractorUri: String? = null

    @Volatile
    private var generation = 0

    private companion object {
        /** 预览帧目标尺寸（官方性能指南：Presentation 降采样省内存提速度）。
         *  2026-10-13 走查 R-2：MMR 路径原先硬编码 320x180，与这里的常量两处口径 */
        const val PREVIEW_WIDTH_PX = 320
        const val PREVIEW_HEIGHT_PX = 180

        /** R63 F-13：单帧抽取最长等待。取 3s：远大于正常网络首帧耗时，
         *  又远小于"用户以为卡死"的阈值。超时按"取不到帧"降级，不影响播放。 */
        const val FRAME_FETCH_TIMEOUT_MS = 3_000L
    }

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
        // R32a：本地（content/file → MMR）与网络流（http/https → 官方 FrameExtractor）都支持
        val supported = uri.startsWith("content://") ||
            uri.startsWith("file://") ||
            uri.startsWith("http://") ||
            uri.startsWith("https://")
        // R63 F-11：必须**无论支持与否都赋值**。原实现 `if (supported) pendingUri = uri`
        // 在不支持时保留了上一个媒体的 uri，于是切到不支持预览的源后继续拖进度条时
        // fetch() 拿到的是**上一部**的 uri → 新视频进度条上显示旧视频的帧，
        // 而且是"看起来完全正常"的错帧（isReady 也仍返回 true）。
        pendingUri = if (supported) uri else null
        return supported
    }

    /** 异步抽帧；结果回调主线程，过期请求（代数不匹配）静默丢弃 */
    fun fetch(positionMs: Long, onFrame: (Bitmap?) -> Unit) {
        val uri = pendingUri ?: return
        val gen = ++generation
        val isNetwork = uri.startsWith("http://") || uri.startsWith("https://")
        // R63 F-12：execute 加 runCatching。R62 给 scheduleRelease 加了守卫并在注释里
        // 写明"executor.shutdown 后 bind() 仍可能被调用"——却没给 fetch 加。
        // 触发路径：release() → shutdown() → bind(支持的源) 重新赋值 pendingUri
        // → fetch() → executor.execute 抛 RejectedExecutionException → **主线程崩溃**。
        // pendingUri 的空判只能挡住"release 后直接 fetch"，挡不住 release→bind→fetch。
        runCatching {
            executor.execute {
                // 整个任务体收口：MMR.setDataSource / FrameExtractor.get().bitmap 等都可能抛
                // IOException/IllegalArgumentException/RuntimeException，一旦冲出 Runnable 会经
                // 线程池未捕获异常处理器直接杀进程（拖动进度条即触发）。失败静默降级为"无预览帧"。
                val frame = runCatching {
                    if (isNetwork) {
                        extractViaFrameExtractor(uri, positionMs, gen)
                    } else {
                        extractViaMmr(uri, positionMs, gen)
                    }
                }.getOrNull()
                // R63 F-14：代数检查**移进 lambda**。原来在 post 之前判（executor 线程），
                // 中间若 release()（generation++）执行，lambda 仍会跑，触碰已销毁的视图
                if (gen == generation) {
                    mainHandler.post {
                        // 二次校验：post 到主线程之间又可能换代（generation 是 @Volatile，主线程读安全）
                        if (gen == generation) onFrame(frame)
                    }
                }
            }
        }
    }

    /** 网络流抽帧（R32a）：官方 FrameExtractor（exoplayer 管线，支持 HLS/DASH/MP4） */
    private fun extractViaFrameExtractor(uri: String, positionMs: Long, gen: Int): Bitmap? {
        try {
            var ex = extractor
            if (ex == null || extractorUri != uri) {
                ex?.close()
                // CLOSEST_SYNC 关键帧级精度（预览够用）+ Presentation 降采样（官方性能指南）
                ex = FrameExtractor.Builder(appContext, MediaItem.fromUri(uri))
                    .setSeekParameters(SeekParameters.CLOSEST_SYNC)
                    .setEffects(listOf(Presentation.createForHeight(PREVIEW_HEIGHT_PX)))
                    .build()
                extractorUri = uri
                extractor = ex
            }
            if (gen != generation) return null
            val future = ex.getFrame(positionMs)
            // getFrame 内部有自己的任务队列；代数过期就取消等待，避免拖动时排队堆积
            if (gen != generation) {
                future.cancel(true)
                return null
            }
            // R63 F-13：get 加超时。原实现是无参 future.get()，且上面的代数检查在 get
            // **之前**——一旦进入阻塞的 get，后续 fetch()（generation++）虽让代数失效，
            // 却**无法唤醒已在 get 里阻塞的线程**。网络半开/代理黑洞/DNS 挂起会让这条
            // 单线程 executor 永久卡死，连带后面排队的 scheduleRelease 释放任务永远执行不到
            // → MediaMetadataRetriever 与 FrameExtractor（含其内部 ExoPlayer 与网络连接）
            // 永久泄漏。3s 超时后本层返回 null，UI 降级为无预览帧。
            return future.get(FRAME_FETCH_TIMEOUT_MS, TimeUnit.MILLISECONDS).bitmap
        } catch (_: Exception) {
            return null
        }
    }

    /** 本地抽帧：MediaMetadataRetriever（R14 原路径，快、零解码管线开销） */
    private fun extractViaMmr(uri: String, positionMs: Long, gen: Int): Bitmap? {
        var r = retriever
        if (r == null || retrieverUri != uri) {
            runCatching { r?.release() }
            // 先清字段：setDataSource 若抛异常，retriever 保持 null，下次会用全新实例重试，
            // 而非命中"retrieverUri==uri 但从未成功 setDataSource"的坏实例。
            retriever = null
            retrieverUri = null
            val fresh = MediaMetadataRetriever()
            try {
                fresh.setDataSource(appContext, Uri.parse(uri))
            } catch (e: Exception) {
                runCatching { fresh.release() }
                throw e // 交由 fetch 的 runCatching 兜底，降级为无预览
            }
            retriever = fresh
            retrieverUri = uri
            r = fresh
        }
        if (gen != generation) return null
        return try {
            extractFrame(r!!, positionMs)
        } catch (_: Exception) {
            null
        }
    }

    /** 解绑当前媒体（切媒体 / 宿主销毁时调用） */
    fun release() {
        generation++
        pendingUri = null
        scheduleRelease()
        // R62：旧实现从不 shutdown——核心线程非守护且不因空闲退出，而本项目存在
        // "Service 保活音频、Activity 被划掉后进程不死"的稳定场景，每轮 lazy 重建
        // 永久泄漏一条线程。shutdown 让已入队任务跑完后线程退出；后续 fetch
        // 因 pendingUri==null 直接短路，无行为损失。
        executor.shutdown()
    }

    private fun scheduleRelease() {
        // R62：executor.shutdown 后 bind() 仍可能被调用（如销毁与重建交替期），
        // execute 会抛 RejectedExecutionException——释放任务本身丢了无影响，静默即可
        runCatching { executor.execute {
            runCatching { retriever?.release() }
            retriever = null
            retrieverUri = null
            runCatching { extractor?.close() }
            extractor = null
            extractorUri = null
        } }
    }

    private fun extractFrame(r: MediaMetadataRetriever, positionMs: Long): Bitmap? {
        val timeUs = positionMs * 1000
        val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            r.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                PREVIEW_WIDTH_PX,
                PREVIEW_HEIGHT_PX,
            )
        } else {
            r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?.let {
                    Bitmap.createScaledBitmap(it, PREVIEW_WIDTH_PX, PREVIEW_HEIGHT_PX, true)
                }
        }
        return bmp
    }
}
