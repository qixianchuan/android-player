package com.atomcode.androidplayer.ui

import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.playback.FavoritesStore
import com.atomcode.androidplayer.session.PlaybackSession
import com.atomcode.androidplayer.util.MediaTitleResolver

/**
 * 收藏管理（V0.8 / R20；R74 自 PlayerDialogs 拆出）：
 * 收藏/取消当前 + 已收藏列表点选二级操作。标题用会话解析结果（R74 修复数字 id 标题）。
 */
internal class FavoritesDialog(
    private val activity: AppCompatActivity,
    private val session: PlaybackSession,
    private val favoritesStore: FavoritesStore,
    private val host: PlayerDialogs.Host,
) {

    fun show() {
        val favs = favoritesStore.all()
        data class Act(val label: String, val run: () -> Unit)
        val acts = mutableListOf<Act>()
        session.currentMediaId?.let { id ->
            val title = session.currentMediaTitle.ifBlank { MediaTitleResolver.resolve(activity, id) }
            if (favoritesStore.contains(id)) {
                acts.add(Act(activity.getString(R.string.favorites_remove)) {
                    favoritesStore.remove(id)
                    activity.toast(R.string.favorites_removed)
                })
            } else {
                acts.add(Act(activity.getString(R.string.favorites_add)) { favoritesStore.add(id, title) })
            }
        }
        favs.forEach { f ->
            // R74：旧版收藏里可能存的是数字 id 标题；显示层按 mediaId 重查 DISPLAY_NAME（查不到则原样）
            val displayTitle = if (MediaTitleResolver.looksLikeNumericId(f.title)) {
                MediaTitleResolver.resolve(activity, f.mediaId)
            } else {
                f.title
            }
            acts.add(Act("▶ $displayTitle") {
                AlertDialog.Builder(activity)
                    .setTitle(displayTitle)
                    .setItems(
                        arrayOf(
                            activity.getString(R.string.favorites_play),
                            activity.getString(R.string.favorites_remove),
                        )
                    ) { d, which ->
                        when (which) {
                            0 -> host.playUrl(f.mediaId)
                            1 -> {
                                favoritesStore.remove(f.mediaId)
                                activity.toast(R.string.favorites_removed)
                            }
                        }
                        d.dismiss()
                    }
                    .show()
            })
        }
        if (acts.isEmpty()) {
            activity.toast(R.string.favorites_none)
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_favorites)
            .setItems(acts.map { it.label }.toTypedArray()) { dialog, which ->
                acts[which].run()
                dialog.dismiss()
            }
            .show()
    }
}