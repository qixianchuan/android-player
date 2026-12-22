package com.atomcode.androidplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import androidx.media3.exoplayer.offline.Download
import com.atomcode.androidplayer.R

/**
 * R76：下载状态文案（从 DownloadController 的 when 抽出，状态 → string 资源映射可单测）。
 * media3 的 DownloadState 常量与文案解耦：新增/未知状态回退 `download_state_unknown`。
 */
@SuppressLint("UnsafeOptInUsageError") // R76：仅引用 Download.STATE_* 常量（media3 离线下载 API 全 @UnstableApi）
internal object DownloadStateText {

    fun labelRes(state: Int): Int = when (state) {
        Download.STATE_DOWNLOADING -> R.string.download_state_downloading
        Download.STATE_QUEUED -> R.string.download_state_queued
        Download.STATE_STOPPED -> R.string.download_state_stopped
        Download.STATE_COMPLETED -> R.string.download_state_completed
        Download.STATE_FAILED -> R.string.download_state_failed
        Download.STATE_REMOVING -> R.string.download_state_removing
        Download.STATE_RESTARTING -> R.string.download_state_restarting
        else -> R.string.download_state_unknown
    }

    /** 只有下载中 / 已暂停带进度百分比，其余状态用无占位符文案 */
    fun isProgress(state: Int): Boolean =
        state == Download.STATE_DOWNLOADING || state == Download.STATE_STOPPED

    fun label(context: Context, state: Int, percent: Int): String {
        val res = labelRes(state)
        return if (isProgress(state)) {
            context.getString(res, percent)
        } else {
            context.getString(res)
        }
    }
}