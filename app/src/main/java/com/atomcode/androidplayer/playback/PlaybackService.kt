package com.atomcode.androidplayer.playback

import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * 后台播放服务（V0.4，专题依据 docs/learning/07 专题一）：
 * - Service 拥有 Player 与 MediaSession（官方推荐所有权模型）
 * - 通知栏控制由 MediaSessionService 自动生成 MediaStyle 通知
 * - 耳机线控/蓝牙/系统媒体控件经 MediaController 连接本会话
 * - 划掉最近任务：播放中默认保活；改为即停（pauseAllPlayersAndStopSelf）
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // V0.5：边播边缓存——DataSource 层注入缓存（docs/learning/01 R4 小结），
            // 所有 MediaItem 的网络读取自动经缓存，对上层业务透明。
            // R13：换离线优先路由——已完整下载的内容走 downloadCache（断网可播），
            // 其余走播放边播缓存链，业务层无感知
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
                    .setDataSourceFactory(OfflineFirstDataSourceFactory(this))
            )
            .build()
        // R19：挂应用级固定 audioSessionId，Equalizer 引擎（AudioFx）据此生效
        player.setAudioSessionId(com.atomcode.androidplayer.audio.AudioFx.sessionId(this))
        // R23：连播队列邻项预加载（官方 PreloadConfiguration，目标 5s）——切项起播更快
        player.setPreloadConfiguration(
            ExoPlayer.PreloadConfiguration(/* targetPreloadDurationUs = */ 5_000_000L)
        )
        // R24：播放事件日志链（状态/加载/错误 → Logcat + 本地文件）
        player.addAnalyticsListener(LoggingAnalyticsListener(this))
        mediaSession = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 07 专题一：划掉最近任务即停（默认行为是播放中保活）
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        // 官方要求成对释放（07 专题一坑清单）
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }
}
