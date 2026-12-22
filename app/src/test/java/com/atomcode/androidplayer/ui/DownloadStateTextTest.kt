package com.atomcode.androidplayer.ui

import android.annotation.SuppressLint
import androidx.media3.exoplayer.offline.Download
import com.atomcode.androidplayer.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R76：下载状态文案映射单测（状态 → string 资源，纯 JUnit）。
 * 守护 8 种状态不遗漏 + 未知态回退 + 只有下载中/已暂停带进度占位符。
 */
@SuppressLint("UnsafeOptInUsageError")
class DownloadStateTextTest {

    @Test
    fun `every known download state maps to its string resource`() {
        assertEquals(R.string.download_state_downloading, DownloadStateText.labelRes(Download.STATE_DOWNLOADING))
        assertEquals(R.string.download_state_queued, DownloadStateText.labelRes(Download.STATE_QUEUED))
        assertEquals(R.string.download_state_stopped, DownloadStateText.labelRes(Download.STATE_STOPPED))
        assertEquals(R.string.download_state_completed, DownloadStateText.labelRes(Download.STATE_COMPLETED))
        assertEquals(R.string.download_state_failed, DownloadStateText.labelRes(Download.STATE_FAILED))
        assertEquals(R.string.download_state_removing, DownloadStateText.labelRes(Download.STATE_REMOVING))
        assertEquals(R.string.download_state_restarting, DownloadStateText.labelRes(Download.STATE_RESTARTING))
    }

    @Test
    fun `unknown state falls back to unknown label`() {
        assertEquals(R.string.download_state_unknown, DownloadStateText.labelRes(999))
        assertEquals(R.string.download_state_unknown, DownloadStateText.labelRes(Int.MIN_VALUE))
    }

    @Test
    fun `progress percent is only used for downloading and stopped states`() {
        assertTrue(DownloadStateText.isProgress(Download.STATE_DOWNLOADING))
        assertTrue(DownloadStateText.isProgress(Download.STATE_STOPPED))
        assertFalse(DownloadStateText.isProgress(Download.STATE_QUEUED))
        assertFalse(DownloadStateText.isProgress(Download.STATE_COMPLETED))
        assertFalse(DownloadStateText.isProgress(Download.STATE_FAILED))
        assertFalse(DownloadStateText.isProgress(Download.STATE_REMOVING))
        assertFalse(DownloadStateText.isProgress(Download.STATE_RESTARTING))
        assertFalse(DownloadStateText.isProgress(999))
    }
}