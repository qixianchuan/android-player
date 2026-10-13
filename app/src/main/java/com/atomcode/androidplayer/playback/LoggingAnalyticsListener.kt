package com.atomcode.androidplayer.playback

import android.content.Context
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.io.File
import java.util.concurrent.Executors

/**
 * 播放事件日志链（R24，服务 V0.9 稳定性）：
 * - 关键事件（状态/加载/错误）→ Logcat + 本地 cacheDir/logs/playback.log 追加
 * - 本地日志用于真机问题回放（配合崩溃文件 cacheDir/crash/ 还原现场）
 * - MVP 不做大小轮转：单文件超 1MB 时重开（简单够用）
 *
 * 2026-10-13 走查 D-1：文件追加移后台线程。ExoPlayer 分析回调在主线程，
 * 原实现每个事件同步 appendText（开闭文件一次）——当前事件频率低（状态变更/错误，
 * 非逐帧）实际影响小，但与 R63 F-17（downloads() 主线程磁盘 I/O）同族；
 * 若未来新增高频事件（onBandwidthSample 等）会直接变成主线程 jank 源。
 * 单线程 executor 保证写入顺序；daemon 线程不阻止进程退出。
 */
@UnstableApi
class LoggingAnalyticsListener(private val context: Context) : AnalyticsListener {

    /** 单线程守护写线程：与 Log.d 的顺序不保证，但文件内行序有保证（串行队列） */
    private val logWriter = Executors.newSingleThreadExecutor { r ->
        Thread(r, "playback-log").apply { isDaemon = true }
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        log(eventTime, "state=$state")
    }

    override fun onLoadError(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
        mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
        error: java.io.IOException,
        wasCanceled: Boolean,
    ) {
        log(eventTime, "loadError=${error.message}")
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
        log(eventTime, "playerError=${error.errorCode} ${error.message}")
    }

    private fun log(eventTime: AnalyticsListener.EventTime, message: String) {
        // R53：空 timeline（onPlayerError / prepare 期）时 getWindow 会抛 IOOBE 崩进程——
        // 日志是旁路组件，任何解析失败都降级为无 mediaId，绝不影响播放主流程
        val mediaId = runCatching {
            eventTime.timeline.getWindow(eventTime.windowIndex, androidx.media3.common.Timeline.Window())
                .mediaItem.mediaId
        }.getOrNull() ?: "-"
        val line = "${System.currentTimeMillis()} mediaId=$mediaId $message"
        Log.d(TAG, line)
        // D-1：文件 I/O 移后台守护线程（executor 拒绝时静默——日志是旁路，不影响播放）
        runCatching {
            logWriter.execute {
                runCatching {
                    val dir = File(context.cacheDir, "logs").apply { mkdirs() }
                    val f = File(dir, "playback.log")
                    if (f.length() > MAX_LOG_BYTES) f.delete()
                    f.appendText("$line\n")
                }
            }
        }
    }

    private companion object {
        const val TAG = "PlayerAnalytics"
        const val MAX_LOG_BYTES = 1L * 1024 * 1024
    }
}
