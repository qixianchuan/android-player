package com.atomcode.androidplayer.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.ui.PlayerView
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.audio.AudioFx
import com.atomcode.androidplayer.kernel.MuteSelectable
import com.atomcode.androidplayer.kernel.PlaylistSelectable
import com.atomcode.androidplayer.kernel.SpeedSelectable
import com.atomcode.androidplayer.kernel.TrackSelectable
import com.atomcode.androidplayer.playback.FavoritesStore
import com.atomcode.androidplayer.render.EffectRenderView
import com.atomcode.androidplayer.session.PlaybackSession

/**
 * 播放相关的对话框与面板（R45 自 MainActivity 抽出，V1.3 架构健康"拆解四"）。
 *
 * 收口内容：滤镜面板、工具面板（AB 循环/逐帧/截图/均衡器/静音/收藏/字幕样式）、
 * 收藏管理、播放队列、轨道与倍速选择——共 10 个对话框/面板。
 *
 * 与之前三个控制器（FloatWindow/Cast/Pip）同一套路：本类只负责"建 UI + 触发动作"，
 * 涉及 Activity 私有状态（渲染视图、模式开关、起播）的一律经 [Host] 回调，
 * 本类不持有 binding、不反向依赖 MainActivity。
 *
 * 注：**离线下载三件套仍留在 Activity**——它们依赖 `OfflineStore`/`DownloadService`
 * （media3 1.11 里均为 @UnstableApi），搬进新文件会让 lint baseline 里的存量条目
 * 失配、产生新的 UnsafeOptInUsageError。按 R41 约定不新增 baseline 条目。
 */
class PlayerDialogs(
    private val activity: AppCompatActivity,
    private val session: PlaybackSession,
    private val favoritesStore: FavoritesStore,
    private val host: Host,
) {

    /** 需要 Activity 私有状态支撑的动作（MainActivity 实现） */
    interface Host {
        val effectView: EffectRenderView
        val playerView: PlayerView
        /** 滤镜模式开关（渲染路径选择，归 Activity 所有）；本类只读不写——
         *  R51 由 R8 usage.txt 反查确认：原先写成 var 后其 setter 从未被调用（被 R8 整个删掉），
         *  收窄为 val 以免暴露一个不存在的写入口 */
        val effectEnabled: Boolean
        val castMode: Boolean
        val floatMode: Boolean
        fun playUrl(url: String, mimeType: String? = null)
        /** 开启滤镜渲染（工具/滤镜面板入口用） */
        fun enableEffect()
        /** 关闭滤镜渲染（滤镜面板"关闭滤镜"按钮用） */
        fun disableEffect()
        /** 字幕样式面板：依赖 PlayerView.subtitleView（media3 1.11 为 @UnstableApi），
         *  为避免新增 lint baseline 条目，实现留在 MainActivity */
        fun showSubtitleStyleDialog()
    }

    // R18 截图回调线程桥（PixelCopy 要求主线程 Handler）
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 崩溃日志读盘的单线程守护 executor（2026-11-08 R67）。
     *
     * 与 D-1（播放日志写盘）、R66（下载列表查询）、SeekFrameFetcher 同族：**主线程不做磁盘 I/O**。
     * 本轮走查确认这条家族此前**没收干净**——崩溃日志查看器整条链路都在主线程：
     * 菜单里的 crashFiles()（目录扫描 + 逐文件 length()）与详情/分享里的 readText()。
     * 其中 readText() 才是真正无上界的那一个（栈文件可达数百 KB，一次性读进 String
     * 再交给 TextView），点一下"崩溃日志"就能掉帧。
     *
     * 目录**扫描**仍留在主线程：工具面板要在弹菜单**之前**知道"有没有日志"才能决定
     * 是否列出该项，这是一个同步布尔；而该目录由 PlayerApp 每次崩溃写一个小文件，
     * 数量与单文件体积都很小。取舍写在这里，避免下轮当成遗漏重提。
     * 生命周期：Activity 销毁时经 [release] 回收（否则每次重建泄漏一条线程）。
     */
    private val crashIoExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "crash-log-io").apply { isDaemon = true }
    }

    /** Activity onDestroy 调用：回收后台读盘线程（与 MainActivity.downloadExecutor 同款） */
    fun release() {
        crashIoExecutor.shutdown()
    }

    // ---------- 滤镜面板（R12/V0.5） ----------

    /** 滤镜入口：先切到滤镜渲染，再弹参数面板 */
    fun showEffectPanel() {
        if (!host.effectEnabled) host.enableEffect()
        showEffectDialog()
    }

    /** 关闭滤镜（面板内按钮） */
    fun disableEffectPanel() = host.disableEffect()

    private fun showEffectDialog() {
        val panel = activity.layoutInflater.inflate(R.layout.view_effect_panel, null)
        val seek = panel.findViewById<SeekBar>(R.id.effectBrightnessSeek)
        val contrastSeek = panel.findViewById<SeekBar>(R.id.effectContrastSeek)
        val saturationSeek = panel.findViewById<SeekBar>(R.id.effectSaturationSeek)
        val temperatureSeek = panel.findViewById<SeekBar>(R.id.effectTemperatureSeek)
        val btnMirror = panel.findViewById<android.widget.Button>(R.id.btnMirror)
        val btnReset = panel.findViewById<android.widget.Button>(R.id.btnResetTransform)
        val btnDisable = panel.findViewById<android.widget.Button>(R.id.btnDisableEffect)

        // 初值回显（0~100/200 刻度 ↔ 各自取值域换算）
        seek.progress = (host.effectView.currentBrightness() * 100).toInt()
        contrastSeek.progress = ((host.effectView.currentContrast() - 0.5f) / 1.0f * 100).toInt()
        saturationSeek.progress = (host.effectView.currentSaturation() / 2f * 200).toInt()
        temperatureSeek.progress = ((host.effectView.currentTemperature() + 0.5f) / 1.0f * 100).toInt()
        btnMirror.setText(
            if (host.effectView.isMirror()) R.string.effect_mirror_on else R.string.effect_mirror_off
        )

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setBrightness(progress / 100f)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        contrastSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setContrast(0.5f + progress / 100f)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        saturationSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setSaturation(progress / 100f)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        temperatureSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setTemperature(progress / 100f - 0.5f)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        btnMirror.setOnClickListener {
            val next = !host.effectView.isMirror()
            host.effectView.setMirror(next)
            btnMirror.setText(if (next) R.string.effect_mirror_on else R.string.effect_mirror_off)
        }
        btnReset.setOnClickListener { host.effectView.resetTransform() }

        val dialog = androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_effect)
            .setView(panel)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        btnDisable.setOnClickListener {
            host.disableEffect()
            dialog.dismiss()
        }
    }

    // ---------- 播放工具面板（R18：AB 循环 / 逐帧 / 截图） ----------

    fun showToolsDialog() {
        val fmt = { ms: Long ->
            val s = ms / 1000
            "%02d:%02d".format(s / 60, s % 60)
        }
        // 动态 actions 列表（EQ 仅 Media3 内核探测后追加）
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
                toast(R.string.tools_loop_off_toast)
            },
            ToolAction(activity.getString(R.string.tools_frame_back)) { stepFrame(-1) },
            ToolAction(activity.getString(R.string.tools_frame_fwd)) { stepFrame(1) },
        )
        // R63 E-08：截图入口做能力探测，与 EQ 的 `kernel is Media3ControllerKernel` 同款套路。
        // saveScreenshot 内部用 PixelCopy（API 24+，但 R19 查证后收窄到 Q=29 起）并要求
        // 非 Cast/非小窗态；这些前置条件原先**只写在函数体里**，工具面板无条件列出该项
        // → API 24~28 设备（minSdk 就是 24）点"截图"必定失败并弹 toast。
        // 判据与 saveScreenshot 的门槛保持同一处语义：SDK >= Q。
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            actions.add(ToolAction(activity.getString(R.string.tools_screenshot)) { saveScreenshot() })
        }
        if (kernel is com.atomcode.androidplayer.kernel.Media3ControllerKernel) {
            actions.add(ToolAction(activity.getString(R.string.tools_equalizer)) { showEqualizerDialog() })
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
        // R20/R21：收藏与字幕样式并入工具面板
        session.currentMediaId?.let { id ->
            val title = id.substringAfterLast('/').ifBlank { id }
            val favLabel = if (favoritesStore.contains(id)) {
                activity.getString(R.string.favorites_remove)
            } else {
                activity.getString(R.string.favorites_add)
            }
            actions.add(
                ToolAction(favLabel) {
                    if (favoritesStore.contains(id)) {
                        favoritesStore.remove(id)
                        toast(R.string.favorites_removed)
                    } else {
                        favoritesStore.add(id, title)
                        toast(R.string.favorites_add)
                    }
                }
            )
        }
        actions.add(ToolAction(activity.getString(R.string.subtitle_style)) { host.showSubtitleStyleDialog() })
        // R60：崩溃日志本地闭环（落盘时已经 CrashRedactor 脱敏，可安全查看/分享）
        if (crashFiles().isNotEmpty()) {
            actions.add(ToolAction(activity.getString(R.string.tools_crash_logs)) { showCrashLogDialog() })
        }
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_tools)
            .setItems(actions.map { it.label }.toTypedArray()) { dialog, which ->
                actions[which].run()
                dialog.dismiss()
            }
            .show()
    }

    private fun toggleLoop() {
        val a = session.loopPointA
        val b = session.loopPointB
        if (session.loopEnabled) {
            session.loopEnabled = false
            toast(R.string.tools_loop_off_toast)
            return
        }
        if (a == null || b == null || a >= b) {
            toast(R.string.tools_loop_need_ab)
            return
        }
        session.loopEnabled = true
        toast(R.string.tools_loop_on_toast)
    }

    /** 逐帧步进：按 25fps 近似（40ms），步进前自动暂停 */
    private fun stepFrame(direction: Int) {
        val k = session.kernel ?: return
        // 2026-10-13 走查 U-2：直播态门卫。原实现无此判断——直播 durationMs==0 时
        // 下面的 coerceIn 上界被压成 0，target 恒为 0 → seekTo(0)：
        // Media3 直播窗口内跳到窗口起点（画面回跳），ijk 近似无效 seek。
        // 与 handleScroll 的 `duration <= 0 return` 直播门卫同族，此处漏防。
        if (k.durationMs <= 0L) {
            toast(R.string.tools_frame_live)
            return
        }
        k.pause()
        val step = 40L * direction
        val target = (k.currentPositionMs + step).coerceIn(0L, (k.durationMs - 1).coerceAtLeast(0L))
        k.seekTo(target)
        if (direction > 0) {
            toast(R.string.tools_frame_hint)
        }
    }

    /**
     * 截图：PixelCopy（API 26+）从窗口复制播放区域——SurfaceView/GLSurfaceView
     * （滤镜模式）通吃，字幕 overlay 一并截到；保存走 MediaStore（Android 10+ 免权限）。
     */
    private fun saveScreenshot() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q ||
            host.castMode ||
            host.floatMode
        ) {
            toast(R.string.tools_screenshot_failed)
            return
        }
        val targetView: View = if (host.effectEnabled) host.effectView else host.playerView
        if (targetView.width <= 0 || targetView.height <= 0) {
            toast(R.string.tools_screenshot_failed)
            return
        }
        val loc = IntArray(2)
        targetView.getLocationOnScreen(loc)
        val bounds = android.graphics.Rect(
            loc[0], loc[1], loc[0] + targetView.width, loc[1] + targetView.height,
        )
        val dest = Bitmap.createBitmap(targetView.width, targetView.height, Bitmap.Config.ARGB_8888)
        val listener = PixelCopy.OnPixelCopyFinishedListener { copyResult ->
            if (copyResult == PixelCopy.SUCCESS) {
                saveBitmapToGallery(dest)
            } else {
                toast(R.string.tools_screenshot_failed)
            }
        }
        PixelCopy.request(activity.window, bounds, dest, listener, mainHandler)
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        val name = "androidplayer_${System.currentTimeMillis()}.jpg"
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AndroidPlayer")
            }
        }
        try {
            val uri = activity.contentResolver.insert(
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
            )
            if (uri == null) throw IllegalStateException("insert failed")
            activity.contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            toast(R.string.tools_screenshot_saved)
        } catch (_: Exception) {
            toast(R.string.tools_screenshot_failed)
        }
    }

    // ---------- 内容生态（V0.8：R20 收藏 / R21 字幕样式） ----------

    /** 收藏管理：收藏/取消当前 + 已收藏列表点选二级操作 */
    fun showFavoritesDialog() {
        val favs = favoritesStore.all()
        data class Act(val label: String, val run: () -> Unit)
        val acts = mutableListOf<Act>()
        session.currentMediaId?.let { id ->
            val title = id.substringAfterLast('/').ifBlank { id }
            if (favoritesStore.contains(id)) {
                acts.add(Act(activity.getString(R.string.favorites_remove)) {
                    favoritesStore.remove(id)
                    toast(R.string.favorites_removed)
                })
            } else {
                acts.add(Act(activity.getString(R.string.favorites_add)) { favoritesStore.add(id, title) })
            }
        }
        favs.forEach { f ->
            acts.add(Act("▶ ${f.title}") {
                androidx.appcompat.app.AlertDialog.Builder(activity)
                    .setTitle(f.title)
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
                                toast(R.string.favorites_removed)
                            }
                        }
                        d.dismiss()
                    }
                    .show()
            })
        }
        if (acts.isEmpty()) {
            toast(R.string.favorites_none)
            return
        }
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_favorites)
            .setItems(acts.map { it.label }.toTypedArray()) { dialog, which ->
                acts[which].run()
                dialog.dismiss()
            }
            .show()
    }

    /** 应用持久化的字幕样式（R21）：Media3 延迟无官方 API（查证见 07 专题十四），样式可调 */
    /** 字幕样式面板（R21）：大小滑杆 + 颜色三选 + 背景开关，实时应用并持久化 */
    /** 均衡器（R19）：Equalizer 挂应用级 audioSessionId，逐频段 SeekBar */
    private fun showEqualizerDialog() {
        // R63 F-3：全部 native 调用收口到 AudioFx.safeCall——R62 的 runCatching 只包住
        // bandLevelRange/numberOfBands 两处，其后 6 处（getEnabled/setEnabled/getCenterFreq/
        // getBandLevel×2/setBandLevel）全是裸调用。javap 实测这些方法与自检方法抛同一批异常，
        // 自检通过不代表后续安全（引擎可在自检后死于 AudioFlinger 重启/路由切换/session 失效），
        // 而 getCenterFreq 就在打开面板的第一个循环体内 → "打开面板第一秒就崩"。
        val range = AudioFx.safeCall(activity) { it.bandLevelRange } // [min, max] milliBel，通常 -1500~1500
        val numBands = AudioFx.safeCall(activity) { it.numberOfBands.toInt() }
        if (range == null || numBands == null) {
            toast(R.string.eq_unsupported)
            return
        }
        val num = numBands

        // 逐频段快照：任一频段读失败即整体放弃（引擎已死，后面再建 UI 也是错的）
        data class Band(val index: Short, val freqMilliHz: Int, val levelMilliBel: Short)
        val bands = ArrayList<Band>(num)
        for (i in 0 until num) {
            val idx = i.toShort()
            val freq = AudioFx.safeCall(activity) { it.getCenterFreq(idx) } ?: run {
                toast(R.string.eq_unsupported); return
            }
            val level = AudioFx.safeCall(activity) { it.getBandLevel(idx) } ?: run {
                toast(R.string.eq_unsupported); return
            }
            bands.add(Band(idx, freq.toInt(), level))
        }

        val container = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val enableSwitch = android.widget.Switch(activity).apply {
            text = activity.getString(R.string.eq_enable)
            isChecked = AudioFx.safeCall(activity) { it.enabled } ?: false
            setOnCheckedChangeListener { _, checked ->
                // 失败静默忽略：引擎已死，用户无从处置，不该因此崩主线程
                AudioFx.safeCall(activity) { eq -> eq.enabled = checked }
            }
        }
        container.addView(enableSwitch)

        for (band in bands) {
            val freqLabel = if (band.freqMilliHz >= 1_000_000) {
                "${band.freqMilliHz / 1_000_000}kHz"
            } else {
                "${band.freqMilliHz / 1000}Hz"
            }
            val levelLabel = android.widget.TextView(activity).apply {
                textSize = 12f
                text = "$freqLabel  ${band.levelMilliBel.toInt() / 100}dB"
            }
            val seek = SeekBar(activity).apply {
                max = range[1].toInt() - range[0].toInt()
                progress = (band.levelMilliBel.toInt() - range[0].toInt())
                    .coerceIn(0, max)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val level = (progress + range[0]).toShort()
                        AudioFx.safeCall(activity) { eq -> eq.setBandLevel(band.index, level) }
                        levelLabel.text = "$freqLabel  ${level.toInt() / 100}dB"
                    }

                    override fun onStartTrackingTouch(sb: SeekBar) {}

                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            }
            container.addView(levelLabel)
            container.addView(seek)
        }

        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(R.string.tools_equalizer)
            .setView(container)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ---------- 播放队列 / 轨道 / 倍速（R11、06 草案可选扩展接口） ----------

    fun showPlaylist() {
        val ps = session.kernel as? PlaylistSelectable
        if (ps == null || ps.itemCount <= 1) {
            toast(R.string.playlist_empty)
            return
        }
        val cur = ps.currentIndex
        val labels = session.currentPlaylist.mapIndexed { i, s ->
            val title = s.uri.substringAfterLast('/').ifBlank { s.uri }
            if (i == cur) "▶ $title" else "   $title"
        }
        androidx.appcompat.app.AlertDialog.Builder(activity)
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
            toast(R.string.track_empty)
            return
        }
        // 自动 + 各轨道（一组内的多档清晰度/多音轨已逐条展开，见 TrackSelectionMapper）
        val labels = mutableListOf(activity.getString(R.string.track_auto))
        labels.addAll(tracks.map { it.label })
        androidx.appcompat.app.AlertDialog.Builder(activity)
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
            toast(R.string.speed_unsupported)
            return
        }
        val presets = speedKernel.speedPresets
        val labels = presets.map { "${it}x" }.toTypedArray()
        val current = speedKernel.currentSpeed()
        val checked = presets.indexOfFirst { it == current }.let { if (it < 0) -1 else it }
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_speed)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                // setSpeed 在 KernelPlayer 核心接口（SpeedSelectable 只补查询）
                session.kernel?.setSpeed(presets[which])
                dialog.dismiss()
            }
            .show()
    }

    // ---------- 崩溃日志（R60：本地闭环——查看/分享/清除，落盘时已脱敏） ----------

    private fun crashFiles(): List<java.io.File> =
        java.io.File(activity.cacheDir, "crash")
            .listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.name }
            ?: emptyList()

    fun showCrashLogDialog() {
        val files = crashFiles()
        if (files.isEmpty()) {
            toast(R.string.crash_none)
            return
        }
        data class Act(val label: String, val run: () -> Unit)
        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
        val acts = files.take(10).map { f ->
            val ts = f.name.removePrefix("crash_").removeSuffix(".txt").toLongOrNull()
            val whenText = ts?.let { fmt.format(java.util.Date(it)) } ?: f.name
            Act("$whenText · ${f.length() / 1024}KB") { showCrashDetail(f) }
        }
        androidx.appcompat.app.AlertDialog.Builder(activity)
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

    /** 崩溃详情：**读盘在后台**（R67，见 [crashIoExecutor]），读完整再回主线程建对话框 */
    private fun showCrashDetail(f: java.io.File) {
        val loading = androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(f.name)
            .setMessage(R.string.crash_loading)
            .setCancelable(true)
            .show()
        runCatching {
            crashIoExecutor.execute {
                val body = runCatching { f.readText() }.getOrDefault("(读取失败)")
                mainHandler.post {
                    if (activity.isDestroyed) return@post
                    loading.dismiss()
                    buildCrashDetailDialog(f, body)
                }
            }
        } // runCatching：release() 已 shutdown 时 submit 抛 RejectedExecutionException
    }

    private fun buildCrashDetailDialog(f: java.io.File, body: String) {
        val tv = android.widget.TextView(activity).apply {
            text = body
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setPadding(48, 24, 48, 24)
        }
        val scroll = android.widget.ScrollView(activity).apply { addView(tv) }
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(f.name)
            .setView(scroll)
            .setPositiveButton(R.string.crash_share) { _, _ -> shareCrash(f) }
            .setNeutralButton(R.string.crash_delete) { _, _ -> f.delete() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 分享崩溃日志：同样**读盘在后台**（R67）——读的是整份文件，不能压在点击事件里 */
    private fun shareCrash(f: java.io.File) {
        runCatching {
            crashIoExecutor.execute {
                val body = runCatching { f.readText() }.getOrDefault("")
                mainHandler.post {
                    if (activity.isDestroyed) return@post
                    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_SUBJECT, f.name)
                        putExtra(android.content.Intent.EXTRA_TEXT, body)
                    }
                    activity.startActivity(android.content.Intent.createChooser(intent, f.name))
                }
            }
        }
    }

    // ---------- 内部 ----------

    private fun toast(resId: Int) {
        android.widget.Toast.makeText(activity, resId, android.widget.Toast.LENGTH_SHORT).show()
    }
}
