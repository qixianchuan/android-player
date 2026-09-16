package com.atomcode.androidplayer.offline

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import com.atomcode.androidplayer.MainActivity
import com.atomcode.androidplayer.R

/**
 * 离线下载前台服务（R13，官方 DownloadService 模型）：
 * - DownloadManager 归 Service 所有（add/remove/pause/resume 指令经 intent 投递）
 * - 前台通知展示聚合进度（DownloadNotificationHelper 官方助手）
 * - 任务持久化在 DownloadIndex：进程被杀重启后自动续传（RESTARTING 态）
 */
@UnstableApi
class PlayerDownloadService : DownloadService(
    /* foregroundNotificationId = */ 1002,
    /* foregroundNotificationUpdateInterval = */ DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    /* channelId = */ DOWNLOAD_CHANNEL_ID,
    /* channelNameResource = */ R.string.download_channel_name,
    /* channelDescriptionResource = */ R.string.download_channel_desc,
) {

    private val notificationHelper by lazy {
        DownloadNotificationHelper(this, DOWNLOAD_CHANNEL_ID)
    }

    // 1.4.1 的 DownloadService 本体无 onDownloadChanged 回调——完成/失败通知走
    // DownloadManager.Listener（onCreate 注册 / onDestroy 注销，与 Service 生命周期对齐）
    private val managerListener = object : DownloadManager.Listener {
        override fun onDownloadChanged(
            manager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            val title = OfflineStore.titleOf(download)
            when (download.state) {
                Download.STATE_COMPLETED -> notify(
                    notificationHelper.buildDownloadCompletedNotification(
                        this@PlayerDownloadService, R.drawable.ic_launcher, contentIntent(), title,
                    )
                )
                Download.STATE_FAILED -> notify(
                    notificationHelper.buildDownloadFailedNotification(
                        this@PlayerDownloadService, R.drawable.ic_launcher, contentIntent(), title,
                    )
                )
                // R51：其余状态（下载中/排队/暂停/删除中/等待恢复）的进度通知由基类的
                // 前台通知负责，这里只补"完成/失败"两条终结通知。显式 else 把意图写出来，
                // 同时消掉 SwitchIntDef 警告（此前被锁进 lint baseline，属于"看着像漏了、
                // 其实是有意"的那类——不写清楚就会一直挂着一条说不明的基线）
                else -> Unit
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // super.onCreate 内部已通过 getDownloadManager() 建立单例，此处注册安全
        OfflineStore.downloadManager(this).addListener(managerListener)
    }

    override fun onDestroy() {
        OfflineStore.downloadManager(this).removeListener(managerListener)
        super.onDestroy()
    }

    override fun getDownloadManager(): DownloadManager = OfflineStore.downloadManager(this)

    // R30 平台合规：Android 15（API 35）起 dataSync 前台服务有 6 小时硬上限，
    // 超时系统回调 onTimeout()，须在数秒内收尾。任务持久化在 DownloadIndex，
    // 服务重启后未完成任务自动续传（RESTARTING 态）。
    override fun onTimeout(startId: Int) {
        notify(
            notificationHelper.buildDownloadFailedNotification(
                this, R.drawable.ic_launcher, contentIntent(),
                getString(R.string.download_timeout),
            )
        )
        stopSelf(startId)
    }

    override fun getScheduler(): Scheduler? = null // MVP：不做条件唤醒调度（重装/重启后手动恢复）

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notFinishedCount: Int,
    ): Notification = notificationHelper.buildProgressNotification(
        this,
        R.drawable.ic_launcher,
        contentIntent(),
        getString(R.string.download_running),
        downloads,
        notFinishedCount,
    )

    private fun notify(notification: Notification) {
        // R41 lint：API 33+ 通知需运行时权限检查（POST_NOTIFICATIONS 已在 Manifest 声明）
        val granted =
            android.os.Build.VERSION.SDK_INT < 33 ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            androidx.core.app.NotificationManagerCompat.from(this).notify(DOWNLOAD_RESULT_NOTIFICATION_ID, notification)
        }
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        /* requestCode = */ 0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val DOWNLOAD_CHANNEL_ID = "offline_downloads"
        private const val DOWNLOAD_RESULT_NOTIFICATION_ID = 1003
    }
}
