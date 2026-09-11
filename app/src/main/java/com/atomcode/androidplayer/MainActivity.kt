package com.atomcode.androidplayer

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.atomcode.androidplayer.databinding.ActivityMainBinding
import com.atomcode.androidplayer.kernel.KernelError
import com.atomcode.androidplayer.kernel.KernelFactory
import com.atomcode.androidplayer.kernel.KernelListener
import com.atomcode.androidplayer.kernel.KernelMediaSource
import com.atomcode.androidplayer.kernel.KernelPlayer
import com.atomcode.androidplayer.kernel.KernelState
import com.atomcode.androidplayer.kernel.IjkPlayerKernel
import com.atomcode.androidplayer.kernel.Media3ControllerKernel
import com.atomcode.androidplayer.kernel.SpeedSelectable
import com.atomcode.androidplayer.kernel.TrackSelectable
import com.atomcode.androidplayer.playback.PlaybackPositionStore

/**
 * V0.4：播放运行在 PlaybackService（后台播放/通知栏控制），Activity 经
 * MediaController 驱动（KernelFactory → Media3ControllerKernel，见 06 草案）。
 * - 内核事件经 KernelListener 转发控制器
 * - onStop 保存断点；释放 Controller 后 Service 继续后台播放
 * - PiP：播放中滑回主屏自动进入（autoEnterEnabled 随播放状态更新）
 */
class MainActivity : AppCompatActivity(), PlayerControllerView.Host {

    private lateinit var binding: ActivityMainBinding

    private var kernel: KernelPlayer? = null

    // 断点续播（07 专题二）：mediaId 主键持久化
    private val positionStore by lazy { PlaybackPositionStore(this) }
    private var currentMediaId: String? = null

    // 外挂字幕（07 专题四）：选一次记住，下次播放自动带上；再次选择替换
    private var subtitleUri: String? = null
    private var subtitleMimeType: String? = null

    private val subtitlePicker =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                subtitleUri = uri.toString()
                subtitleMimeType = resolveSubtitleMime(uri)
                android.widget.Toast.makeText(this, R.string.subtitle_selected, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

    /** 字幕 MIME 推断：系统对 .srt 常返回 text/plain（无法被 Media3 解析为字幕），按扩展名兜底 */
    private fun resolveSubtitleMime(uri: android.net.Uri): String {
        val fromSystem = contentResolver.getType(uri)
        if (fromSystem != null && fromSystem != "text/plain") return fromSystem
        return when (uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()) {
            "vtt", "webvtt" -> androidx.media3.common.MimeTypes.TEXT_VTT
            else -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP // srt 及未知扩展默认 SRT
        }
    }

    private val kernelListener = object : KernelListener {
        override fun onStateChanged(state: KernelState) {
            binding.controllerView.onKernelStateChanged(state)
            if (state == KernelState.ENDED) {
                // 播完：store.save 会按 >95% 规则清记录，这里显式清一次兜底
                currentMediaId?.let { positionStore.clear(it) }
            }
            updatePipParams(playing = state == KernelState.PLAYING)
        }

        override fun onProgressChanged(positionMs: Long, bufferedPercentage: Int) {
            binding.controllerView.onKernelProgress(positionMs, bufferedPercentage)
        }

        override fun onError(error: KernelError) {
            // V0.3 先做最小提示；分类重试策略在 V0.4 完善
            android.widget.Toast.makeText(
                this@MainActivity,
                getString(R.string.play_error, error.category.name, error.message ?: ""),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnPlayMp4.setOnClickListener { playUrl(SAMPLE_MP4) }
        binding.btnPlayHls.setOnClickListener { playUrl(SAMPLE_HLS, MIME_HLS) }
        binding.btnPlayDash.setOnClickListener { playUrl(SAMPLE_DASH, MIME_DASH) }

        // 自定义 URL 输入（V0.1 验收收尾）：MIME 按扩展名自动识别
        val urlPlay = {
            val text = binding.etUrl.text.toString().trim()
            if (text.isEmpty()) {
                android.widget.Toast.makeText(this, R.string.url_empty, android.widget.Toast.LENGTH_SHORT).show()
            } else {
                playUrl(text, guessMime(text))
            }
        }
        binding.btnPlayUrl.setOnClickListener { urlPlay() }
        binding.etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                urlPlay()
                true
            } else {
                false
            }
        }

        binding.controllerView.bind(this)
        // 默认解锁：重力感应自动转屏（全屏按钮只切换锁定后的横竖方向）
        applyOrientation()

        setupLocalVideos()
        loadHistory() // 必须在 setupLocalVideos 之后：HistoryAdapter 在那时已挂载
    }

    // 方向锁（V0.2 收尾，SharedPreferences 持久化）
    private val prefs by lazy { getSharedPreferences("player_prefs", MODE_PRIVATE) }
    private var orientationLocked = prefs.getBoolean("orientation_locked", false)

    override val isOrientationLocked: Boolean
        get() = orientationLocked

    override fun onToggleOrientationLock() {
        orientationLocked = !orientationLocked
        prefs.edit().putBoolean("orientation_locked", orientationLocked).apply()
        applyOrientation()
    }

    /** 锁定时锁定当前方向（LOCKED 语义：冻结为锁定瞬间的方向）；解锁时 FULL_SENSOR 重力感应 */
    private fun applyOrientation() {
        requestedOrientation = if (orientationLocked) {
            ActivityInfo.SCREEN_ORIENTATION_LOCKED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    // Host 接口：控制器只读的内核引用
    override val kernelRef: KernelPlayer?
        get() = kernel

    override fun onToggleFullscreen() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    // 外挂字幕选择（07 专题四）：打开系统文件选择器，支持 SRT/WebVTT
    override fun onPickSubtitle() {
        subtitlePicker.launch(
            arrayOf(
                "application/x-subrip",
                "text/vtt",
                "text/plain", // 部分 ROM 把 .srt 识别为 text/plain
            )
        )
    }

    /** 流类型识别（01 文档：M3U8→HLS / MPD→DASH / 其余按 MP4 走） */
    private fun guessMime(url: String): String? {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") -> MIME_HLS
            path.endsWith(".mpd") -> MIME_DASH
            else -> null // 无 MIME 时 Media3 按 URI 探测（MP4 直链够用）
        }
    }

    // 视频比例切换（V0.5）：循环 resizeMode，Tip 实时反馈当前模式
    override fun onCycleResizeMode() {
        val modes = intArrayOf(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH,
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT,
        )
        val names = listOf(
            getString(R.string.ratio_fit),
            getString(R.string.ratio_fill),
            getString(R.string.ratio_zoom),
            getString(R.string.ratio_fixed_width),
            getString(R.string.ratio_fixed_height),
        )
        val current = binding.playerView.resizeMode
        val next = modes.indexOf(current).let { if (it < 0) 0 else (it + 1) % modes.size }
        binding.playerView.resizeMode = modes[next]
        android.widget.Toast.makeText(this, names[next], android.widget.Toast.LENGTH_SHORT).show()
    }

    // 倍速播放（V0.5，06 草案 SpeedSelectable 可选扩展接口）
    override fun onShowSpeedPicker() {
        val speedKernel = kernel as? SpeedSelectable
        if (speedKernel == null) {
            android.widget.Toast.makeText(this, R.string.speed_unsupported, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val presets = speedKernel.speedPresets
        val labels = presets.map { "${it}x" }.toTypedArray()
        val current = speedKernel.currentSpeed()
        val checked = presets.indexOfFirst { it == current }.let { if (it < 0) -1 else it }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_speed)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                speedKernel.setSpeed(presets[which])
                dialog.dismiss()
            }
            .show()
    }

    // 清晰度/音轨/字幕轨切换（06 草案 TrackSelectable 可选扩展接口）
    override fun onShowTracks() {
        val selectable = kernel as? TrackSelectable
        val tracks = selectable?.availableTracks()
        if (tracks.isNullOrEmpty()) {
            android.widget.Toast.makeText(this, R.string.track_empty, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        // 自动 + 各轨道
        val labels = mutableListOf(getString(R.string.track_auto))
        labels.addAll(tracks.map { it.label })
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ctrl_tracks)
            .setItems(labels.toTypedArray()) { _, which ->
                // which==0 → 恢复自动；否则按 TrackInfo.index（真实 groups 下标）选中
                selectable.selectTrack(if (which == 0) null else tracks[which - 1].index)
            }
            .show()
    }

    // ---------- 画中画 PiP（V0.4，专题依据 docs/learning/07 专题三） ----------

    /**
     * autoEnterEnabled 要尽早、随播放参数变化更新（07 专题三坑清单）：
     * 播放中滑回主屏自动进 PiP；暂停态不自动进入。
     */
    private fun updatePipParams(playing: Boolean) {
        if (!supportsPip()) return
        val params = android.app.PictureInPictureParams.Builder()
            .setAutoEnterEnabled(playing)
            .build()
        // setPictureInPictureParams 需 API 26+；supportsPip 已含版本判断
        setPictureInPictureParamsCompat(params)
    }

    private fun setPictureInPictureParamsCompat(params: android.app.PictureInPictureParams) {
        // autoEnterEnabled 需要 API 26+（supportsPip 已含系统特性判断）
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            setPictureInPictureParams(params)
        }
    }

    private fun supportsPip(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
        val pm = packageManager
        return pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // PiP 模式：隐藏控制层与操作按钮，只留画面；恢复时切回
        val uiVisible = !isInPictureInPictureMode
        binding.controllerView.visibility = if (uiVisible) View.VISIBLE else View.GONE
        binding.sourceBar.visibility = if (uiVisible) View.VISIBLE else View.GONE
        binding.localHeader.visibility = if (uiVisible) View.VISIBLE else View.GONE
        binding.localList.visibility = if (uiVisible) View.VISIBLE else View.GONE
    }

    private fun playUrl(url: String, mimeType: String? = null) {
        releaseKernel()
        val k = KernelFactory.create(this)
        k.setListener(kernelListener)
        kernel = k
        currentMediaId = url
        // 渲染挂载：连接就绪后内核自动把 MediaController 挂给 PlayerView；
        // ijk 内核则从 PlayerView 取 Surface 桥接（两内核渲染入口不同，见 06 草案）
        when (k) {
            is Media3ControllerKernel -> k.attachPlayerView(binding.playerView)
            is IjkPlayerKernel -> k.attachPlayerView(binding.playerView)
        }
        // 断点续播：读上次位置，>0 则从断点起播
        val startPos = positionStore.get(url)
        // MediaController 连接 Service 是异步的，kernel 内部已做 pending 暂存，UI 层无需感知
        k.prepare(
            KernelMediaSource(
                uri = url,
                mimeType = mimeType,
                startPositionMs = startPos,
                subtitleUri = subtitleUri,
                subtitleMimeType = subtitleMimeType,
            )
        )
        k.play()
        // 播放历史：记标题与最后观看时间（title 取 URI 末段，07 专题二主键=mediaId）
        positionStore.saveMeta(url, url.substringAfterLast('/').ifBlank { url })
        loadHistory()
    }

    // ---------- 本地视频库（V0.3：MediaStore 扫描；V0.5：文件夹分组 + 排序） ----------

    /** 排序模式循环顺序（点"排序"按钮循环切换） */
    private enum class SortMode(val labelRes: Int) {
        NAME(R.string.local_sort_name),
        SIZE(R.string.local_sort_size),
        DURATION(R.string.local_sort_duration),
    }

    private var sortMode = SortMode.NAME

    private fun setupLocalVideos() {
        binding.btnRefreshLocal.setOnClickListener {
            if (!hasReadPermission()) {
                requestReadPermission()
            } else {
                loadLocalVideos()
            }
        }
        binding.btnSortLocal.setOnClickListener { cycleSortMode() }
        binding.localList.layoutManager = LinearLayoutManager(this)
        binding.localList.adapter = VideoAdapter { source -> playUrl(source) }

        // 播放历史（轮 C）：点选续播 / 清空（清全部断点+历史）
        binding.historyList.layoutManager = LinearLayoutManager(this)
        binding.historyList.adapter = HistoryAdapter { mediaId -> playUrl(mediaId) }
        binding.btnClearHistory.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setMessage(R.string.history_clear_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    positionStore.clearAll()
                    loadHistory()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        // 缓存管理（轮 D，01 R4：SimpleCache 记账与驱逐）
        updateCacheInfo()
        binding.btnClearCache.setOnClickListener {
            com.atomcode.androidplayer.playback.PlaybackCache.clearAll()
            updateCacheInfo()
            android.widget.Toast.makeText(this, R.string.cache_cleared, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    /** 已用缓存大小（SimpleCache.cacheSize 增量记账，O(1)） */
    private fun updateCacheInfo() {
        val mb = com.atomcode.androidplayer.playback.PlaybackCache.currentSizeBytes() / (1024.0 * 1024.0)
        binding.cacheInfo.text = getString(R.string.cache_size, mb)
    }

    private fun loadHistory() {
        val entries = positionStore.allHistory()
        (binding.historyList.adapter as? HistoryAdapter)?.submit(
            entries.takeIf { it.isNotEmpty() }
                ?: listOf(PlaybackPositionStore.HistoryEntry("", getString(R.string.history_empty), 0L, 0L))
        )
    }

    /** 排序模式循环：名称 → 大小 → 时长 → 名称，按钮文字同步更新后重排 */
    private fun cycleSortMode() {
        sortMode = when (sortMode) {
            SortMode.NAME -> SortMode.SIZE
            SortMode.SIZE -> SortMode.DURATION
            SortMode.DURATION -> SortMode.NAME
        }
        binding.btnSortLocal.setText(sortMode.labelRes)
        loadLocalVideos()
    }

    private fun hasReadPermission(): Boolean =
        checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestReadPermission() {
        requestPermissions(arrayOf(android.Manifest.permission.READ_MEDIA_VIDEO), REQ_PERMISSION)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSION && grantResults.firstOrNull() ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            loadLocalVideos()
        }
    }

    private fun loadLocalVideos() {
        val list = mutableListOf<LocalVideo>()
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            android.provider.MediaStore.Video.Media._ID,
            android.provider.MediaStore.Video.Media.DISPLAY_NAME,
            android.provider.MediaStore.Video.Media.DURATION,
            android.provider.MediaStore.Video.Media.SIZE,
            android.provider.MediaStore.Video.Media.BUCKET_DISPLAY_NAME, // 所在文件夹名（分组用）
        )
        contentResolver.query(collection, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.DISPLAY_NAME)
            val durCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.SIZE)
            val bucketCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val contentUri = android.content.ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                list.add(
                    LocalVideo(
                        uri = contentUri.toString(),
                        name = cursor.getString(nameCol) ?: "",
                        durationMs = cursor.getLong(durCol),
                        sizeBytes = cursor.getLong(sizeCol),
                        folder = cursor.getString(bucketCol) ?: "其他",
                    )
                )
            }
        }
        // 分组：按文件夹聚合，文件夹间按名称排序；组内按当前排序模式排
        val grouped = list.groupBy { it.folder }
            .toSortedMap(compareBy { it })
            .map { (folder, videos) ->
                val sorted = when (sortMode) {
                    SortMode.NAME -> videos.sortedBy { it.name.lowercase() }
                    SortMode.SIZE -> videos.sortedByDescending { it.sizeBytes }
                    SortMode.DURATION -> videos.sortedByDescending { it.durationMs }
                }
                folder to sorted
            }
        (binding.localList.adapter as? VideoAdapter)?.submit(grouped)
    }

    data class LocalVideo(
        val uri: String,
        val name: String,
        val durationMs: Long = 0L,
        val sizeBytes: Long = 0L,
        val folder: String = "",
    )

    /** 播放历史 Adapter（轮 C）：单行显示 标题 + 断点位置 + 观看时间 */
    private class HistoryAdapter(
        private val onClick: (String) -> Unit,
    ) : RecyclerView.Adapter<HistoryAdapter.VH>() {

        private val items = mutableListOf<PlaybackPositionStore.HistoryEntry>()

        fun submit(list: List<PlaybackPositionStore.HistoryEntry>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(
                LayoutInflater.from(parent.context)
                    .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
            )

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = items[position]
            val text = holder.text
            if (e.mediaId.isBlank()) {
                // 空态占位行
                text.text = e.title
                text.isEnabled = false
                text.setOnClickListener(null)
                text.setPadding(32, 24, 32, 24)
                return
            }
            val posSec = e.positionMs / 1000
            text.text = "${e.title}（断点 ${posSec / 60}:${"%02d".format(posSec % 60)}）"
            text.setPadding(32, 16, 32, 16)
            text.isEnabled = true
            text.setOnClickListener { onClick(e.mediaId) }
        }

        override fun getItemCount(): Int = items.size
    }

    /** 列表行：文件夹头 或 视频（分组浏览模型） */
    private sealed class Row {
        data class Folder(val name: String) : Row()
        data class Video(val item: LocalVideo) : Row()
    }

    private class VideoAdapter(
        private val onClick: (String) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val rows = mutableListOf<Row>()

        fun submit(grouped: List<Pair<String, List<LocalVideo>>>) {
            rows.clear()
            grouped.forEach { (folder, videos) ->
                if (videos.isNotEmpty()) {
                    rows.add(Row.Folder(folder))
                    videos.forEach { rows.add(Row.Video(it)) }
                }
            }
            notifyDataSetChanged()
        }

        class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Folder) TYPE_FOLDER else TYPE_VIDEO

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(
                LayoutInflater.from(parent.context)
                    .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
            )

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val text = (holder as VH).text
            when (val row = rows[position]) {
                is Row.Folder -> {
                    text.text = "📁 ${row.name}"
                    text.setPadding(32, 24, 32, 12)
                    text.isEnabled = false
                    text.setOnClickListener(null)
                }
                is Row.Video -> {
                    val v = row.item
                    val meta = formatMeta(v)
                    text.text = if (meta.isEmpty()) v.name else "${v.name}（$meta）"
                    text.setPadding(64, 16, 32, 16)
                    text.isEnabled = true
                    text.setOnClickListener { onClick(v.uri) }
                }
            }
        }

        private fun formatMeta(v: LocalVideo): String {
            val parts = mutableListOf<String>()
            if (v.durationMs > 0) {
                val totalSec = v.durationMs / 1000
                parts.add("%02d:%02d".format(totalSec / 60, totalSec % 60))
            }
            if (v.sizeBytes > 0) {
                val mb = v.sizeBytes / (1024.0 * 1024.0)
                parts.add(if (mb >= 1024) "%.2fGB".format(mb / 1024) else "%.1fMB".format(mb))
            }
            return parts.joinToString(" · ")
        }

        override fun getItemCount(): Int = rows.size

        private companion object {
            const val TYPE_FOLDER = 0
            const val TYPE_VIDEO = 1
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // 解除控制器绑定，避免持有 View 泄漏
        binding.controllerView.unbind()
    }

    override fun onStop() {
        super.onStop()
        // 退出前落盘当前进度（07 专题二：onStop 节点保存 currentPosition）
        val k = kernel
        val mediaId = currentMediaId
        if (k != null && mediaId != null) {
            positionStore.save(mediaId, k.currentPositionMs, k.durationMs)
        }
        // 释放 Controller 但不销毁 Service：播放转入后台继续（07 专题一），
        // 返回 App 后重新点选即从断点恢复
        releaseKernel()
    }

    private fun releaseKernel() {
        kernel?.release()
        kernel = null
    }

    companion object {
        // docs/learning/05 §A 公开测试流
        private const val SAMPLE_MP4 =
            "https://storage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
        private const val SAMPLE_HLS = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
        private const val SAMPLE_DASH =
            "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd"

        private const val MIME_HLS = "application/x-mpegURL"
        private const val MIME_DASH = "application/dash+xml"

        private const val REQ_PERMISSION = 1001
    }
}
