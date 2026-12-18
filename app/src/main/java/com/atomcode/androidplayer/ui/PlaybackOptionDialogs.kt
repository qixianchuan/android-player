package com.atomcode.androidplayer.ui

import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.kernel.PlaylistSelectable
import com.atomcode.androidplayer.kernel.SpeedSelectable
import com.atomcode.androidplayer.kernel.TrackSelectable
import com.atomcode.androidplayer.session.PlaybackSession
import com.atomcode.androidplayer.util.MediaTitleResolver

/**
 * 播放队列 / 轨道 / 倍速选择（R11、06 草案可选扩展接口；R74 自 PlayerDialogs 拆出）。
 * 队列项标题优先用 KernelMediaSource.title（本地库 DISPLAY_NAME），缺失才回退 URI 末段。
 */
internal class PlaybackOptionDialogs(
    private val activity: AppCompatActivity,
    private val session: PlaybackSession,
) {

    fun showPlaylist() {
        val ps = session.kernel as? PlaylistSelectable
        if (ps == null || ps.itemCount <= 1) {
            activity.toast(R.string.playlist_empty)
            return
        }
        val cur = ps.currentIndex
        val labels = session.currentPlaylist.mapIndexed { i, s ->
            val title = s.title?.trim()?.takeIf { it.isNotEmpty() }
                ?: MediaTitleResolver.fallbackTitle(s.uri)
            if (i == cur) "▶ $title" else "   $title"
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_playlist)
            .setItems(labels.toTypedArray()) { dialog, which ->
                if (which != cur) ps.selectIndex(which) // SEEK 语义，onMediaItemChanged 统一落盘旧项
                dialog.dismiss()
            }
            .show()
    }

    /** 清晰度/音轨/字幕轨切换（06 草案 TrackSelectable 可选扩展接口） */
    fun showTracks() {
        val selectable = session.kernel as? TrackSelectable
        val tracks = selectable?.availableTracks()
        if (selectable == null || tracks.isNullOrEmpty()) {
            activity.toast(R.string.track_empty)
            return
        }
        // 自动 + 各轨道（一组内的多档清晰度/多音轨已逐条展开，见 TrackSelectionMapper）
        val labels = mutableListOf(activity.getString(R.string.track_auto))
        labels.addAll(tracks.map { it.label })
        AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_tracks)
            .setItems(labels.toTypedArray()) { _, which ->
                // which==0 → 恢复自动；否则按 TrackInfo 的 (组下标, 组内轨下标) 精确选中
                selectable.selectTrack(if (which == 0) null else tracks[which - 1])
            }
            .show()
    }

    /** 倍速（V0.5，06 草案 SpeedSelectable 可选扩展接口） */
    fun showSpeedPicker() {
        val speedKernel = session.kernel as? SpeedSelectable
        if (speedKernel == null) {
            activity.toast(R.string.speed_unsupported)
            return
        }
        val presets = speedKernel.speedPresets
        val labels = presets.map { PlayerDialogLogic.speedLabel(it) }.toTypedArray()
        val checked = PlayerDialogLogic.speedCheckedIndex(presets, speedKernel.currentSpeed())
        AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_speed)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                // setSpeed 在 KernelPlayer 核心接口（SpeedSelectable 只补查询）
                session.kernel?.setSpeed(presets[which])
                dialog.dismiss()
            }
            .show()
    }
}