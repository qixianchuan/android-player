package com.atomcode.androidplayer.ui

import android.content.Intent
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.atomcode.androidplayer.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 崩溃日志查看/分享/清除（R60 本地闭环，R74 自 PlayerDialogs 拆出）：
 * - 目录扫描留在主线程（工具面板需同步判断"有没有日志"）；详情/分享读盘在单线程守护 executor（R67）
 * - 日志落盘时已由 CrashRedactor 脱敏，可安全查看/分享
 */
internal class CrashLogDialog(private val activity: AppCompatActivity) {

    // R18 主线程回调（读盘完成后建对话框）
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 单线程守护 executor：生命周期在 [release] 回收（否则每次重建泄漏一条线程） */
    private val crashIoExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "crash-log-io").apply { isDaemon = true }
    }

    fun release() {
        crashIoExecutor.shutdown()
    }

    fun hasFiles(): Boolean = crashFiles().isNotEmpty()

    private fun crashFiles(): List<File> =
        File(activity.cacheDir, "crash")
            .listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.name }
            ?: emptyList()

    fun show() {
        val files = crashFiles()
        if (files.isEmpty()) {
            activity.toast(R.string.crash_none)
            return
        }
        data class Act(val label: String, val run: () -> Unit)
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val acts = files.take(10).map { f ->
            val label = PlayerDialogLogic.crashLogLabel(f.name, f.length()) { fmt.format(Date(it)) }
            Act(label) { showDetail(f) }
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.tools_crash_logs)
            .setItems(acts.map { it.label }.toTypedArray()) { dialog, which ->
                acts[which].run()
                dialog.dismiss()
            }
            .setNeutralButton(R.string.crash_clear_all) { _, _ ->
                crashFiles().forEach { it.delete() }
            }
            .show()
    }

    /** 崩溃详情：读盘在后台，读完整再回主线程建对话框 */
    private fun showDetail(f: File) {
        val loading = AlertDialog.Builder(activity)
            .setTitle(f.name)
            .setMessage(R.string.crash_loading)
            .setCancelable(true)
            .show()
        val readFailed = activity.getString(R.string.crash_read_failed)
        runCatching {
            crashIoExecutor.execute {
                val body = runCatching { f.readText() }.getOrDefault(readFailed)
                mainHandler.post {
                    if (activity.isDestroyed) return@post
                    loading.dismiss()
                    buildDetailDialog(f, body)
                }
            }
        } // runCatching：release() 已 shutdown 时 submit 抛 RejectedExecutionException
    }

    private fun buildDetailDialog(f: File, body: String) {
        val tv = TextView(activity).apply {
            text = body
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding(48, 24, 48, 24)
        }
        val scroll = ScrollView(activity).apply { addView(tv) }
        AlertDialog.Builder(activity)
            .setTitle(f.name)
            .setView(scroll)
            .setPositiveButton(R.string.crash_share) { _, _ -> shareCrash(f) }
            .setNeutralButton(R.string.crash_delete) { _, _ -> f.delete() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 分享崩溃日志：同样读盘在后台——读的是整份文件，不能压在点击事件里 */
    private fun shareCrash(f: File) {
        runCatching {
            crashIoExecutor.execute {
                val body = runCatching { f.readText() }.getOrDefault("")
                mainHandler.post {
                    if (activity.isDestroyed) return@post
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, f.name)
                        putExtra(Intent.EXTRA_TEXT, body)
                    }
                    activity.startActivity(Intent.createChooser(intent, f.name))
                }
            }
        }
    }
}