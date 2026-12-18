package com.atomcode.androidplayer.ui

import androidx.appcompat.app.AppCompatActivity
import androidx.media3.ui.PlayerView
import com.atomcode.androidplayer.playback.FavoritesStore
import com.atomcode.androidplayer.render.EffectRenderView
import com.atomcode.androidplayer.session.PlaybackSession

/**
 * 播放相关的对话框与面板（R45 自 MainActivity 抽出，V1.3 架构健康"拆解四"）。
 *
 * R74 拆解：本类收缩为**门面 + Host 契约**（648 → ~80 行），实现按职责分文件：
 * - [EffectDialog]：滤镜参数面板（亮度/对比度/饱和度/色温/镜像/复位）
 * - [ToolsDialog]：工具面板（AB 循环/逐帧/截图/静音/收藏/字幕样式/崩溃日志入口）
 * - [EqualizerDialog]：均衡器逐频段滑杆
 * - [FavoritesDialog]：收藏管理
 * - [PlaybackOptionDialogs]：播放队列 / 轨道 / 倍速选择
 * - [CrashLogDialog]：崩溃日志查看/分享/清除（后台读盘线程生命周期在 [release]）
 * - [PlayerDialogLogic]/[EffectScale]：纯逻辑（可单测，见 PlayerDialogLogicTest）
 *
 * 与之前三个控制器（FloatWindow/Cast/Pip）同一套路：只负责"建 UI + 触发动作"，
 * 涉及 Activity 私有状态（渲染视图、模式开关、起播）的一律经 [Host] 回调。
 *
 * 注：**离线下载三件套仍留在 Activity**——它们依赖 `OfflineStore`/`DownloadService`
 * （media3 1.11 里均为 @UnstableApi），搬进新文件会让 lint baseline 里的存量条目
 * 失配、产生新的 UnsafeOptInUsageError。按 R41 约定不新增 baseline 条目。
 */
class PlayerDialogs(
    activity: AppCompatActivity,
    session: PlaybackSession,
    favoritesStore: FavoritesStore,
    private val host: Host,
) {

    /** 需要 Activity 私有状态支撑的动作（MainActivity 实现） */
    interface Host {
        val effectView: EffectRenderView
        val playerView: PlayerView
        /** 滤镜模式开关（渲染路径选择，归 Activity 所有）；本类只读不写 */
        val effectEnabled: Boolean
        val castMode: Boolean
        val floatMode: Boolean
        fun playUrl(url: String, mimeType: String? = null)
        /** 开启滤镜渲染（工具/滤镜面板入口用） */
        fun enableEffect()
        /** 关闭滤镜渲染（滤镜面板"关闭滤镜"按钮用） */
        fun disableEffect()
        /** 字幕样式面板：依赖 PlayerView.subtitleView（@UnstableApi），实现留在 MainActivity */
        fun showSubtitleStyleDialog()
    }

    private val effectDialog = EffectDialog(activity, host)
    private val equalizerDialog = EqualizerDialog(activity)
    private val crashLogDialog = CrashLogDialog(activity)
    private val toolsDialog = ToolsDialog(activity, session, favoritesStore, host, equalizerDialog, crashLogDialog)
    private val favoritesDialog = FavoritesDialog(activity, session, favoritesStore, host)
    private val optionDialogs = PlaybackOptionDialogs(activity, session)

    /** Activity onDestroy 调用：回收崩溃日志后台读盘线程（幂等，经 [CrashLogDialog.release]） */
    fun release() {
        crashLogDialog.release()
    }

    // ---------- 滤镜面板（R12/V0.5） ----------

    /** 滤镜入口：先切到滤镜渲染，再弹参数面板 */
    fun showEffectPanel() {
        if (!host.effectEnabled) host.enableEffect()
        effectDialog.show()
    }

    /** 关闭滤镜（面板内按钮） */
    fun disableEffectPanel() = host.disableEffect()

    // ---------- 工具 / 收藏 / 字幕样式 ----------

    fun showToolsDialog() = toolsDialog.show()

    fun showFavoritesDialog() = favoritesDialog.show()

    // ---------- 播放队列 / 轨道 / 倍速 ----------

    fun showPlaylist() = optionDialogs.showPlaylist()

    fun showTracks() = optionDialogs.showTracks()

    fun showSpeedPicker() = optionDialogs.showSpeedPicker()

    // ---------- 崩溃日志 ----------

    fun showCrashLogDialog() = crashLogDialog.show()
}