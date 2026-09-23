package com.atomcode.androidplayer.playback

import android.content.Context
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.io.File

/**
 * 播放事件日志链（R24，服务 V0.9 稳定性）：
 * - 关键事件（状态/加载/错误）→ Logcat + 本地 cacheDir/logs/playback.log 追加
 * - 本地日志用于真机问题回放（配合崩溃文件 cacheDir/crash/ 还原现场）
 * - MVP 不做大小轮转：单文件超 1MB 时重开（简单够用）
 */
@UnstableApi
class LoggingAnalyticsListener(private val context: Context) : AnalyticsListener {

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
        runCatching {
            val dir = File(context.cacheDir, "logs").apply { mkdirs() }
            val f = File(dir, "playback.log")
            if (f.length() > MAX_LOG_BYTES) f.delete()
            f.appendText("$line\n")
        }
    }

    private companion object {
        const val TAG = "PlayerAnalytics"
        const val MAX_LOG_BYTES = 1L * 1024 * 1024
    }
}
