package com.atomcode.androidplayer.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.kernel.Media3ControllerKernel
import com.atomcode.androidplayer.kernel.MuteSelectable
import com.atomcode.androidplayer.playback.FavoritesStore
import com.atomcode.androidplayer.session.PlaybackSession
import com.atomcode.androidplayer.util.MediaTitleResolver

/**
 * 播放工具面板（R18：AB 循环 / 逐帧 / 截图；R20/R21 收藏与字幕样式入口；R74 自 PlayerDialogs 拆出）。
 * 行为与拆前一致；逐帧/循环/时间格式纯逻辑在 [PlayerDialogLogic]。
 */
internal class ToolsDialog(
    private val activity: AppCompatActivity,
    private val session: PlaybackSession,
    private val favoritesStore: FavoritesStore,
    private val host: PlayerDialogs.Host,
    private val equalizerDialog: EqualizerDialog,
    private val crashLogDialog: CrashLogDialog,
) {
    // R18 截图回调线程桥（PixelCopy 要求主线程 Handler）
    private val mainHandler = Handler(Looper.getMainLooper())

    fun show() {
        val fmt = { ms: Long -> PlayerDialogLogic.formatTimeMs(ms) }
        data class ToolAction(val label: String, val run: () -> Unit)
        val kernel = session.kernel
        val actions = mutableListOf(
            ToolAction(activity.getString(R.string.tools_set_a) + "（${fmt(kernel?.currentPositionMs ?: 0L)}）") {
                session.loopPointA = kernel?.currentPositionMs
            },
            ToolAction(activity.getString(R.string.tools_set_b) + "（${fmt(kernel?.currentPositionMs ?: 0L)}）") {
                session.loopPointB = kernel?.currentPositionMs
            },
            ToolAction(
                if (session.loopEnabled) {
                    activity.getString(R.string.tools_loop_off)
                } else {
                    activity.getString(R.string.tools_loop_on)
                }
            ) { toggleLoop() },
            ToolAction(activity.getString(R.string.tools_loop_clear)) {
                session.loopPointA = null
                session.loopPointB = null
                session.loopEnabled = false
                activity.toast(R.string.tools_loop_off_toast)
            },
            ToolAction(activity.getString(R.string.tools_frame_back)) { stepFrame(-1) },
            ToolAction(activity.getString(R.string.tools_frame_fwd)) { stepFrame(1) },
        )
        // R63 E-08：截图入口做能力探测（Q=29 起且非 Cast/非小窗态）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            actions.add(ToolAction(activity.getString(R.string.tools_screenshot)) { saveScreenshot() })
        }
        if (kernel is Media3ControllerKernel) {
            actions.add(ToolAction(activity.getString(R.string.tools_equalizer)) { equalizerDialog.show() })
        }
        // R32c：设备静音开关（MuteSelectable 能力探测；ijk 内核不展示）
        (kernel as? MuteSelectable)?.let { mute ->
            actions.add(
                ToolAction(
                    if (mute.isMuted()) {
                        activity.getString(R.string.mute_off)
                    } else {
                        activity.getString(R.string.mute_on)
                    }
                ) {
                    mute.setMuted(!mute.isMuted())
                }
            )
        }
        // R20/R21：收藏与字幕样式并入工具面板（R74：标题用会话解析结果，不再取 URI 数字末段）
        session.currentMediaId?.let { id ->
            val title = session.currentMediaTitle.ifBlank { MediaTitleResolver.resolve(activity, id) }
            val favLabel = if (favoritesStore.contains(id)) {
                activity.getString(R.string.favorites_remove)
            } else {
                activity.getString(R.string.favorites_add)
            }
            actions.add(
                ToolAction(favLabel) {
                    if (favoritesStore.contains(id)) {
                        favoritesStore.remove(id)
                        activity.toast(R.string.favorites_removed)
                    } else {
                        favoritesStore.add(id, title)
                        activity.toast(R.string.favorites_add)
                    }
                }
            )
        }
        actions.add(ToolAction(activity.getString(R.string.subtitle_style)) { host.showSubtitleStyleDialog() })
        // R60：崩溃日志本地闭环（落盘时已经 CrashRedactor 脱敏，可安全查看/分享）
        if (crashLogDialog.hasFiles()) {
            actions.add(ToolAction(activity.getString(R.string.tools_crash_logs)) { crashLogDialog.show() })
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_tools)
            .setItems(actions.map { it.label }.toTypedArray()) { dialog, which ->
                actions[which].run()
                dialog.dismiss()
            }
            .show()
    }

    private fun toggleLoop() {
        when (PlayerDialogLogic.loopToggleAction(session.loopEnabled, session.loopPointA, session.loopPointB)) {
            PlayerDialogLogic.LoopToggle.DISABLE -> {
                session.loopEnabled = false
                activity.toast(R.string.tools_loop_off_toast)
            }
            PlayerDialogLogic.LoopToggle.NEED_AB -> activity.toast(R.string.tools_loop_need_ab)
            PlayerDialogLogic.LoopToggle.ENABLE -> {
                session.loopEnabled = true
                activity.toast(R.string.tools_loop_on_toast)
            }
        }
    }

    /** 逐帧步进：按 25fps 近似（40ms），步进前自动暂停；直播态门卫在 PlayerDialogLogic */
    private fun stepFrame(direction: Int) {
        val k = session.kernel ?: return
        val target = PlayerDialogLogic.frameStepTarget(k.currentPositionMs, k.durationMs, direction)
        if (target == null) {
            activity.toast(R.string.tools_frame_live)
            return
        }
        k.pause()
        k.seekTo(target)
        if (direction > 0) {
            activity.toast(R.string.tools_frame_hint)
        }
    }

    /**
     * 截图：PixelCopy 从窗口复制播放区域——SurfaceView/GLSurfaceView（滤镜模式）通吃，
     * 字幕 overlay 一并截到；保存走 MediaStore（Android 10+ 免权限）。
     */
    private fun saveScreenshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || host.castMode || host.floatMode) {
            activity.toast(R.string.tools_screenshot_failed)
            return
        }
        val targetView: View = if (host.effectEnabled) host.effectView else host.playerView
        if (targetView.width <= 0 || targetView.height <= 0) {
            activity.toast(R.string.tools_screenshot_failed)
            return
        }
        val loc = IntArray(2)
        targetView.getLocationOnScreen(loc)
        val bounds = Rect(loc[0], loc[1], loc[0] + targetView.width, loc[1] + targetView.height)
        val dest = Bitmap.createBitmap(targetView.width, targetView.height, Bitmap.Config.ARGB_8888)
        val listener = PixelCopy.OnPixelCopyFinishedListener { copyResult ->
            if (copyResult == PixelCopy.SUCCESS) {
                saveBitmapToGallery(dest)
            } else {
                activity.toast(R.string.tools_screenshot_failed)
            }
        }
        PixelCopy.request(activity.window, bounds, dest, listener, mainHandler)
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        val name = PlayerDialogLogic.screenshotFileName(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AndroidPlayer")
            }
        }
        try {
            val uri = activity.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) throw IllegalStateException("insert failed")
            activity.contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            activity.toast(R.string.tools_screenshot_saved)
        } catch (_: Exception) {
            activity.toast(R.string.tools_screenshot_failed)
        }
    }
}