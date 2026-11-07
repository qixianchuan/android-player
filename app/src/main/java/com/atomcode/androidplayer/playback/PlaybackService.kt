package com.atomcode.androidplayer.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * 后台播放服务（V0.4，专题依据 docs/learning/07 专题一）：
 * - Service 拥有 Player 与 MediaSession（官方推荐所有权模型）
 * - 通知栏控制由 MediaSessionService 自动生成 MediaStyle 通知
 * - 耳机线控/蓝牙/系统媒体控件经 MediaController 连接本会话
 * - 划掉最近任务：播放中默认保活；改为即停（pauseAllPlayersAndStopSelf）
 *
 * R32b：邻项预加载升级为官方 DefaultPreloadManager（1.11.0 红利）——
 * 播放器经 Builder.buildExoPlayer() 创建，与预加载管理器共享渲染器/LoadControl（官方集成路径，
 * javap 实测签名见 docs/notes/）；R23 的 ExoPlayer.PreloadConfiguration（只 prep 不选轨）退役。
 */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var preloadManager: DefaultPreloadManager? = null

    /** 当前播放下标（预加载优先级控制的参照点） */
    private var currentPlayingIndex = 0

    /** 已加入预加载管理器的 uri → MediaItem（队列变化时做增量增删） */
    private val preloadedUris = LinkedHashMap<String, MediaItem>()

    /**
     * 邻项优先级：策略收口在 PreloadPolicy（R33 纯函数化，纳入测试网）。
     * 相邻 ±1 项缓存开头 5s（起播秒开），±2 项 prep 到可播，更远不预载。
     */
    private inner class AdjacentPreloadControl :
        TargetPreloadStatusControl<Int, DefaultPreloadManager.PreloadStatus> {
        override fun getTargetPreloadStatus(rankingData: Int): DefaultPreloadManager.PreloadStatus =
            PreloadPolicy.targetFor(rankingData, currentPlayingIndex)
    }

    override fun onCreate() {
        super.onCreate()
        // R32b：DefaultPreloadManager 与播放器共享组件（官方推荐：MediaSourceFactory 一致，
        // 离线优先路由/缓存链在预加载与播放两条路径上行为相同）。
        // 集成顺序（javap 实测）：Builder.buildExoPlayer() 先造出与 manager 共享
        // 渲染器/LoadControl 的 player，再 Builder.build() 造 manager
        val builder = DefaultPreloadManager.Builder(this, AdjacentPreloadControl())
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
                    .setDataSourceFactory(OfflineFirstDataSourceFactory(this))
            )
            // R64 修复（P0，队列播放全灭）：必须给预加载管理器配 Cache。
            // PreloadPolicy 的 ±1 邻项档返回 specifiedRangeCached（字节码 stage=-1），该档在
            // DefaultPreloadManager 内部走 PreCacheHelper 分支，而 preCacheHelperFactory
            // 只在 Builder.setCache 被调用时才创建——缺省即 NPE
            // "DefaultPreloadManager wasn't configured with a Cache"。
            // 本地点击=整文件夹入队（onLocalVideoClick），队列≥2 项必有一个 ±1 邻居 →
            // syncPreloadQueue 在 onTimelineChanged 里抛 NPE → 会话操作整体失败 →
            // 播放永远停在 IDLE（无异常弹窗、无错误回调，静默）。该缺陷自 R32b 接入
            // DefaultPreloadManager 起存在，63 轮从未上机所以从未暴露（首日"能播"是因为
            // 当时 Movies 目录只有 1 个视频、无邻居；R64 模拟器 logcat 实证 NPE 栈）。
            // 接 PlaybackCache 单例（与播放链同源，R32b 注释宣称的"预加载与播放两条路径
            // 行为相同"至此才真正成立）；SimpleCache 单目录单实例约束不破坏（同一实例）。
            .setCache(PlaybackCache.get(this))
        val player = builder.buildExoPlayer()
        player.setSeekBackIncrementMs(10_000)
        player.setSeekForwardIncrementMs(10_000)
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true,
        )
        // R19：挂应用级固定 audioSessionId，Equalizer 引擎（AudioFx）据此生效
        player.setAudioSessionId(com.atomcode.androidplayer.audio.AudioFx.sessionId(this))
        // R24：播放事件日志链（状态/加载/错误 → Logcat + 本地文件）
        player.addAnalyticsListener(LoggingAnalyticsListener(this))
        // R32b：队列变化 → 同步进预加载管理器（增量 add/remove + 当前下标 + 重排序）
        player.addListener(
            object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    syncPreloadQueue(player)
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    currentPlayingIndex = player.currentMediaItemIndex
                    preloadManager?.setCurrentPlayingIndex(currentPlayingIndex)
                }
            }
        )
        val manager = builder.build()
        preloadManager = manager
        // R51：必须挂 sessionActivity——否则**点媒体通知不回 App**。media3 的
        // DefaultMediaNotificationProvider 只在 sessionActivity 非空时才 setContentIntent；
        // 同一字段也是系统媒体控件 / 车机 / 手表"打开应用"入口的依据。
        // SINGLE_TOP：App 已在前台时不叠一个新 MainActivity 实例（本 Activity 是默认 standard
        // 启动模式），已存在则走 onNewIntent 复用。
        val sessionActivity = PendingIntent.getActivity(
            this,
            /* requestCode = */ 0,
            Intent(this, com.atomcode.androidplayer.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()
    }

    /** 把播放队列增量同步进预加载管理器：新增项按其队列下标作为 rankingData 加入，消失项移除 */
    private fun syncPreloadQueue(player: Player) {
        val manager = preloadManager ?: return
        val current = LinkedHashMap<String, MediaItem>()
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            val uri = item.localConfiguration?.uri?.toString() ?: continue
            current[uri] = item
            if (!preloadedUris.containsKey(uri)) {
                manager.add(item, i)
            }
        }
        preloadedUris.keys.filterNot { it in current }.forEach { uri ->
            preloadedUris[uri]?.let { manager.remove(it) }
        }
        preloadedUris.clear()
        preloadedUris.putAll(current)
        currentPlayingIndex = player.currentMediaItemIndex
        manager.setCurrentPlayingIndex(currentPlayingIndex)
        manager.invalidate()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 07 专题一：划掉最近任务时**播放中保活、非播放态即停**。
        //
        // 2026-11-08 R67：本方法的类 KDoc 与这里原先的注释都写"改为即停
        // （pauseAllPlayersAndStopSelf）"，但实现只调了 stopSelf()——**注释与实现矛盾**
        // （同族：R66 第四例漏在契约文本、R67 K1 漏在同一方法内的顺序）。差别不只是措辞：
        //   · stopSelf() 只停服务，不经过 MediaSessionService 的"暂停全部播放器"收尾，
        //     播放器状态由随后的 onDestroy 直接 release；
        //   · pauseAllPlayersAndStopSelf() 是官方给的这对语义的原子操作
        //     （javap 实测 MediaSessionService.onTaskRemoved 的默认实现正是
        //      `if (!isPlaybackOngoing || !isAnySessionPlaying) pauseAllPlayersAndStopSelf()`）。
        // 现按文档语义落地；"播放中保活"分支保持不变。
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        // 官方要求成对释放（07 专题一坑清单）；R32b：预加载管理器先于播放器释放
        preloadManager?.release()
        preloadManager = null
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }
}
