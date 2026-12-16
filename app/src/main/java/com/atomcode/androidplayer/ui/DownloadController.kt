package com.atomcode.androidplayer.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadService
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.offline.OfflineStore
import com.atomcode.androidplayer.offline.PlayerDownloadService
import java.util.concurrent.Executors

/**
 * 离线下载控制器（R70 自 MainActivity 抽出，架构提升第 2 步）：
 * - 当前媒体发起下载 / 失败态重试（R51）
 * - 下载管理对话框：后台查询任务快照（R66 executor）→ 状态相关操作（暂停/恢复/播放/重试/删除）
 * - 下载查询线程池的创建与回收（release 由 Activity.onDestroy 调）
 *
 * 当前媒体 id 与"播放已下载条目"经 Host 回传 Activity（下载层不反向依赖会话层）。
 */
class DownloadController(
    private val activity: AppCompatActivity,
    private val host: Host,
) {
    interface Host {
        val currentMediaId: String?
        fun playUrl(url: String)
    }

    /**
     * 下载列表查询的后台线程池（单线程，2026-10-13 R66）。
     *
     * 与 D-1（日志写盘移守护线程）、D-3（下载列表查询移后台）同族：主线程 I/O 一律移出。
     * D-3 用的是裸 `Thread {}.start()`——每点一次按钮建一个无界线程；本仓唯一有界的
     * 参考实现是 D-1 的单线程 executor。此处对齐：单线程保证查询顺序且池可回收，
     * daemon 线程不阻止进程退出，[release] 收尾（否则 Activity 重建会逐个泄漏线程）。
     */
    private val downloadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "downloads-query").apply { isDaemon = true }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // 同 showDownloadActions：整段是 media3 离线下载 API（全 @UnstableApi），调用点整体豁免
    @SuppressLint("UnsafeOptInUsageError")
    fun downloadCurrent() {
        val id = host.currentMediaId
        if (id == null) {
            Toast.makeText(activity, R.string.download_none, Toast.LENGTH_SHORT).show()
            return
        }
        // R51：已存在的任务里，**失败态**要允许从这里重试（否则用户点"下载"只得到
        // "已在下载列表"，却没有任何前进的路）；进行中/已完成的仍按原逻辑提示已存在。
        val existing = OfflineStore.download(activity, id)
        val retryingFailed = existing != null &&
            existing.state == Download.STATE_FAILED
        if (existing != null && !retryingFailed) {
            Toast.makeText(activity, R.string.download_exists, Toast.LENGTH_SHORT).show()
            return
        }
        val title = id.substringAfterLast('/').ifBlank { id }
        // 重试直接复用原 request（保留缓存分片）；新建则按当前标题构造
        val request = existing?.request ?: OfflineStore.buildRequest(id, title)
        // R62：foreground=true——用户显式发起的下载应当立刻以前台服务驱动
        // （官方 DemoDownloadService 同款）；旧实现传 false，退后台/划任务后服务随时被停，
        // 配合 getScheduler() 补齐前，未完成任务只能用户重进 App 手动重试
        DownloadService.sendAddDownload(
            activity,
            PlayerDownloadService::class.java,
            request,
            /* foreground = */ true,
        )
        // 重试同样是"重新入队"，沿用同一条提示（不会误导成"已在列表"）
        Toast.makeText(activity, R.string.download_added, Toast.LENGTH_SHORT).show()
    }

    /** 下载管理：全量任务快照 → 点选弹出对应操作（状态相关：暂停/恢复/播放/删除） */
    // R70：OfflineStore.downloads() 是 media3 离线下载 API（@UnstableApi）——随代码自 MainActivity 迁出后，
    // 按 R51 约定在调用点就地豁免，不往 lint-baseline 追加条目（见 notes/r51-code-review.md）
    @SuppressLint("UnsafeOptInUsageError")
    fun showDownloadsDialog() {
        // 2026-10-13 走查 D-3（R63 F-17 挂账销项）：OfflineStore.downloads() 是
        // **同步磁盘 I/O**（DefaultDownloadIndex → FrameworkSQLiteOpenHelper），
        // 原实现直接在按钮点击（主线程）里跑——任务多时对话框弹出前主线程 jank。
        // 移后台线程查询，回来后构建对话框；Activity 已销毁则丢弃（isDestroyed 守卫）。
        // store 内部自行转 applicationContext，传入 activity 不会泄漏。
        val loading = AlertDialog.Builder(activity)
            .setTitle(R.string.downloads_manage)
            .setMessage(R.string.downloads_loading)
            .setCancelable(true)
            .show()
        runCatching {
            downloadExecutor.execute {
                val list = OfflineStore.downloads(activity)
                mainHandler.post {
                    if (activity.isDestroyed) return@post
                    loading.dismiss()
                    if (list.isEmpty()) {
                        Toast.makeText(activity, R.string.download_none, Toast.LENGTH_SHORT).show()
                        return@post
                    }
                    showDownloadsListDialog(list)
                }
            }
        } // runCatching：onDestroy 已 shutdown 时 submit 会抛 RejectedExecutionException
    }

    /** 下载列表对话框本体（查询结果回来后构建，见 showDownloadsDialog） */
    @SuppressLint("UnsafeOptInUsageError")
    private fun showDownloadsListDialog(list: List<Download>) {
        val labels = list.map { d ->
            val title = OfflineStore.titleOf(d)
            val suffix = when (d.state) {
                Download.STATE_DOWNLOADING -> "下载中 ${d.percentDownloaded.toInt()}%"
                Download.STATE_QUEUED -> "排队"
                Download.STATE_STOPPED -> "已暂停 ${d.percentDownloaded.toInt()}%"
                Download.STATE_COMPLETED -> "已完成"
                Download.STATE_FAILED -> "失败"
                Download.STATE_REMOVING -> "删除中"
                Download.STATE_RESTARTING -> "等待恢复"
                else -> "未知"
            }
            "[$suffix] $title"
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.downloads_manage)
            .setItems(labels.toTypedArray()) { dialog, which ->
                showDownloadActions(list[which])
                dialog.dismiss()
            }
            .show()
    }

    // 本函数通篇在驱动 media3 的离线下载 API（DownloadService / Download.* 全为 @UnstableApi），
    // 按 R51 约定在调用点整体豁免，不再往 lint-baseline 追加条目（见 notes/r51-code-review.md）
    @SuppressLint("UnsafeOptInUsageError")
    private fun showDownloadActions(download: Download) {
        val id = download.request.id
        val actions = buildList {
            when (download.state) {
                Download.STATE_DOWNLOADING,
                Download.STATE_QUEUED,
                -> add(R.string.download_action_pause to "pause")

                Download.STATE_STOPPED,
                Download.STATE_RESTARTING,
                -> add(R.string.download_action_resume to "resume")

                Download.STATE_COMPLETED ->
                    add(R.string.download_action_play to "play")

                // R51：失败任务此前只能删除、无法重试（用户得删掉再加一遍）。
                // 注意**不能**用 sendResumeDownloads：失败是终态，AndroidX 的
                // DownloadManager.syncTasks() 根本不会遍历到它（终态不在 downloads 列表里，
                // 遇到 STATE_FAILED 直接抛 IllegalStateException），点了不会有任何反应。
                // 正确做法是重新 addDownload 同一 request —— mergeRequest() 对终态任务
                // 按"新建下载"处理并置回 QUEUED；已下载的分片仍在 Cache 里，不会从头再来。
                Download.STATE_FAILED ->
                    add(R.string.download_action_retry to "retry")

                // 正在删除：无额外操作，仅保留下面的"删除"（显式列出以覆盖 SwitchIntDef 警告）
                Download.STATE_REMOVING -> Unit
            }
            add(R.string.download_action_delete to "delete")
        }
        val labels = actions.map { activity.getString(it.first) }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle(OfflineStore.titleOf(download))
            // R63 E-09：显式声明 pause/resume 是**全局**指令。
            // media3 的 sendPauseDownloads/sendResumeDownloads 作用于全部任务
            // （逐任务控制要改用 DownloadManager 直接改状态），而这个对话框是**按单个任务**弹的，
            // 用户在"42% movie.mp4"的菜单里点"全部暂停"，看不出会影响其他正在下载的任务。
            // 文案本身已写"全部"，但入口按单任务呈现 → 行为与呈现不符。
            .setMessage(
                if (actions.any { it.second == "pause" || it.second == "resume" })
                    activity.getString(R.string.download_actions_global_hint)
                else null
            )
            .setItems(labels) { dialog, which ->
                when (actions[which].second) {
                    "pause" -> DownloadService.sendPauseDownloads(
                        activity, PlayerDownloadService::class.java, false,
                    )

                    // R62：resume 后用户期望"正在下"，前台驱动（同 addDownload）
                    "resume" -> DownloadService.sendResumeDownloads(
                        activity, PlayerDownloadService::class.java, true,
                    )

                    "play" -> host.playUrl(id)

                    // 重试 = 重新入队同一 request（见 actions 里的说明：失败态不能用 resume）
                    "retry" -> DownloadService.sendAddDownload(
                        activity,
                        PlayerDownloadService::class.java,
                        download.request,
                        /* foreground = */ true, // R62：同 addDownload
                    )

                    "delete" -> DownloadService.sendRemoveDownload(
                        activity, PlayerDownloadService::class.java, id, false,
                    )
                }
                dialog.dismiss()
            }
            .show()
    }

    /**
     * R66：回收下载查询线程池（不 shutdownNow——中断在跑的 SQLite 查询比留下
     * 队列内残余任务更糟；残余任务回主线程后由 isDestroyed 守卫丢弃）。
     */
    fun release() {
        downloadExecutor.shutdown()
    }
}