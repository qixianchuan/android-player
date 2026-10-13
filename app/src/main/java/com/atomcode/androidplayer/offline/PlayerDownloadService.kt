package com.atomcode.androidplayer.offline

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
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
                    notificationId(download),
                    notificationHelper.buildDownloadCompletedNotification(
                        this@PlayerDownloadService, R.drawable.ic_stat_download, contentIntent(), title,
                    )
                )
                Download.STATE_FAILED -> {
                    // R62：按异常类型映射"存储空间不足"文案——写满 filesDir 的 IOException
                    // 此前与网络失败同文案，用户无从判断该清磁盘还是查网络。
                    // javap 实证 1.11 的 buildDownloadFailedNotification 只有 4 参（末位是
                    // notificationTitle），无 channelDescription 形参——分类文案拼进 title
                    val reason = getString(
                        if (isOutOfSpace(finalException)) R.string.download_failed_no_space
                        else R.string.download_failed
                    )
                    notify(
                        notificationId(download),
                        notificationHelper.buildDownloadFailedNotification(
                            this@PlayerDownloadService, R.drawable.ic_stat_download, contentIntent(),
                            "$title · $reason",
                        )
                    )
                }
                // R62：任务被删除时取消残留的终结通知（旧实现无人 cancel，点进去指向已删内容）。
                // javap 实证 1.11 Download 无 STATE_CANCELING（用户取消后走 FAILED），REMOVING 即删除态
                Download.STATE_REMOVING -> cancelNotification(download)
                // R51：其余状态（下载中/排队/暂停/删除中/等待恢复）的进度通知由基类的
                // 前台通知负责。显式 else 把意图写出来，同时消掉 SwitchIntDef 警告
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
    override fun onTimeout(startId: Int, flags: Int) {
        // R62：1.11 签名为 onTimeout(int, int)（javap 实证）。stopSelf(startId) 即按
        // startId 守护地停服务；平台 stopSelf(startId, flags) 两参形版本属 API 35 新增，
        // 本地 compile stub 尚未暴露（候选实测只有 0/1 参），不冒险引用
        notify(
            DOWNLOAD_TIMEOUT_NOTIFICATION_ID,
            notificationHelper.buildDownloadFailedNotification(
                this, R.drawable.ic_stat_download, contentIntent(),
                getString(R.string.download_timeout),
            )
        )
        stopSelf(startId)
    }

    // R62：补上官方 PlatformScheduler（media3 1.11 无 SystemJobScheduler——javap 实证
    // scheduler 包只有 PlatformScheduler/Scheduler/Requirements*）——配合 sendAddDownloads
    // 改 foreground=true，使系统在"需求未满足"时于后台驱动下载。
    //
    // R63 F-7 实证纠正（本段原注释把收益夸大了）：
    // PlatformScheduler **不是"服务被杀后重启"的后备电源**。javap -c
    // DownloadService$DownloadManagerHelper.updateScheduler() 的三条分支：
    //     if (scheduler == null) return !isWaitingForRequirements;
    //     if (!isWaitingForRequirements) { cancelScheduler(); return true; }
    //     ... scheduler.schedule(...)
    // 即 Job **只在 isWaitingForRequirements()==true（等网络/等存储）时才创建**；
    // 联网正常下载走 cancelScheduler() 分支，系统里根本没有 Job，
    // 对该主场景 R62 前后行为完全相同。若将来要"被杀后续传"，需改用 WorkManager。
    override fun getScheduler(): Scheduler = PlatformScheduler(this, SCHEDULER_JOB_ID)

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notFinishedCount: Int,
    ): Notification = notificationHelper.buildProgressNotification(
        this,
        R.drawable.ic_stat_download,
        contentIntent(),
        getString(R.string.download_running),
        downloads,
        notFinishedCount,
    )

    /** R62：终结通知按任务分 id——旧实现共用单 id，多任务连下只留最后一条 */
        private fun notificationId(download: Download): Int =
            // R63 F-8：改用全量 hashCode 取非负低位，并**避开 1002/1004/1005 三个固定 id**。
            // 原式 `1003 + (hash and 0xFFFF)` 有两个具体问题：
            // ① 16 位桶 → 约 300 个任务时至少一次碰撞概率 ≈ 50%，两条完成通知互相顶掉；
            // ② `hash and 0xFFFF == 1` 时 id 恰为 1004 == DOWNLOAD_TIMEOUT_NOTIFICATION_ID，
            //    该任务的通知会被 onTimeout 的通知覆盖、被 cancelNotification 误清。
            // 现在把 hash 折叠到 [1006, 0x7FFFFFFF] 区段，与三个固定 id 完全不重叠；
            // 区间内碰撞概率随任务数上升极慢（2^25 桶），且用户可从下载列表自愈。
            (download.request.id.hashCode() and 0x1FFFFF) + 1006


    private fun cancelNotification(download: Download) {
        androidx.core.app.NotificationManagerCompat.from(this).cancel(notificationId(download))
    }

    /** 存储写失败的类型识别（IOException 族 + SQLiteFull；不放裸 message 匹配免误判网络文案） */
    private fun isOutOfSpace(e: Exception?): Boolean {
        var t: Throwable? = e
        while (t != null) {
            val msg = t.message?.lowercase() ?: ""
            val spaceHint = msg.contains("no space") || msg.contains("insufficient space") ||
                msg.contains("space left")
            if (t::class.java.simpleName == "SQLiteFullException") return true
            if (t is java.io.IOException && spaceHint) return true
            t = t.cause
        }
        return false
    }

    private fun notify(id: Int, notification: Notification) {
        // R41 lint：API 33+ 通知需运行时权限检查（POST_NOTIFICATIONS 已在 Manifest 声明）
        val granted =
            android.os.Build.VERSION.SDK_INT < 33 ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            androidx.core.app.NotificationManagerCompat.from(this).notify(id, notification)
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
        private const val DOWNLOAD_TIMEOUT_NOTIFICATION_ID = 1004
        // R62：PlatformScheduler 的 Job 槽位（整型，与系统其它 JobScheduler 任务区分即可）
        private const val SCHEDULER_JOB_ID = 1005
        // 2026-10-13 走查 D-2：删除死常量 DOWNLOAD_RESULT_NOTIFICATION_ID(1003)——
        // R63 F-8 改哈希分段取 id 后它再无使用方。删除后"避开三个固定 id"的注释
        // 与事实精确对齐（1002 前台 / 1004 超时 / 1005 Job）。
    }
}
