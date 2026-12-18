package com.atomcode.androidplayer.ui

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.data.LibraryRepository
import com.atomcode.androidplayer.databinding.ActivityMainBinding
import com.atomcode.androidplayer.playback.PlaybackCache
import com.atomcode.androidplayer.playback.PlaybackPositionStore
import com.atomcode.androidplayer.util.MediaTitleResolver

/**
 * 本地媒体库控制器（R70 自 MainActivity 抽出，架构提升第 2 步）：
 * - 本地视频列表：刷新 / 排序循环（名称→大小→时长）/ 搜索 300ms 防抖（R22 U-4）
 * - 本地视频读取权限：按版本选权限名（R45）+ Android 14 部分授权识别（R63 E-12）
 * - 播放历史列表：点选续播入口 / 清空（断点 + 历史）
 * - 缓存占用展示与清空（SimpleCache 增量记账，E-07 起随历史刷新顺带更新）
 *
 * 状态（sortMode / 最近一次分组结果 lastGrouped / 搜索防抖 Handler）全部收口本类；
 * 点播入口经 Host 回传 Activity（Activity 负责组队为 KernelMediaSource 并交 session 播放）。
 * 生命周期：setup() 在 onCreate 中调用；release() 由 Activity.onDestroy 调（撤掉未执行的防抖扫描）。
 */
class LocalLibraryController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val positionStore: PlaybackPositionStore,
    private val host: Host,
) {
    interface Host {
        /** 本地视频点选：video 为被点项，group 为所在文件夹按当前排序的整组（队列来源） */
        fun onLocalVideoSelected(video: LibraryRepository.LocalVideo, group: List<LibraryRepository.LocalVideo>)

        /** 历史列表点选：按 mediaId 断点续播 */
        fun onHistorySelected(mediaId: String)
    }

    /** 排序模式循环顺序（点"排序"按钮循环切换）；模型与比较逻辑在 LibraryRepository.SortMode */
    private var sortMode = LibraryRepository.SortMode.NAME

    /** 最近一次本地列表分组结果（本地点选 → 整组队列的定位用，R11） */
    private var lastGrouped: List<Pair<String, List<LibraryRepository.LocalVideo>>> = emptyList()

    /**
     * R22 搜索防抖（2026-10-13 走查 U-4）：300ms。
     *
     * 原实现 afterTextChanged 每字符触发一次 loadLocalVideos——
     * ContentResolver 查询 + cursor 全量遍历 + 分组排序全在主线程，
     * 大媒体库（数千条）连续输入时可见卡顿。防抖后连续输入只扫一次。
     */
    private val searchDebounce = Handler(Looper.getMainLooper())
    private val searchRunnable = Runnable { loadLocalVideos() }

    fun setup() {
        binding.btnRefreshLocal.setOnClickListener {
            if (!hasReadPermission()) {
                requestReadPermission()
            } else {
                loadLocalVideos()
            }
        }
        binding.btnSortLocal.setOnClickListener { cycleSortMode() }
        binding.localList.layoutManager = LinearLayoutManager(activity)
        binding.localList.adapter = VideoAdapter { v -> onLocalVideoClick(v) }

        // 播放历史（轮 C）：点选续播 / 清空（清全部断点+历史）
        binding.historyList.layoutManager = LinearLayoutManager(activity)
        binding.historyList.adapter = HistoryAdapter { mediaId -> host.onHistorySelected(mediaId) }
        binding.btnClearHistory.setOnClickListener {
            AlertDialog.Builder(activity)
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
        binding.btnClearCache.setOnClickListener { clearCache() }
        // R22 本地库搜索（2026-10-13 走查 U-4：加 300ms 防抖，见 searchDebounce）
        binding.etSearchLocal.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                searchDebounce.removeCallbacks(searchRunnable)
                searchDebounce.postDelayed(searchRunnable, SEARCH_DEBOUNCE_MS)
            }
        })
    }

    /** 播放历史刷新（历史列表 + 缓存占用），由 Activity 在 onCreate 与切换媒体后调用 */
    fun loadHistory() {
        // R63 E-07：借本函数顺带刷新缓存占用。原先 updateCacheInfo() 只在
        // setupLocalVideos()（onCreate）与"清空缓存"后被调，而 onCreate 时
        // PlaybackCache.cache 还是 null（首次播放才创建）→ 初始恒显示 0MB，
        // 且之后无论播了多少都再不刷新，用户看到的是**一个永久不变的数字**。
        // currentSizeBytes() 是 O(1) 的 cacheSpace 增量记账（V0.5 设计），随时读都便宜。
        updateCacheInfo()
        // R74：旧版历史记录可能把本地数字 id 当标题存了；显示层按 mediaId 重查 DISPLAY_NAME
        //（仅显示修复，不改写原记录；下次播放该条由 PlaybackSession.recordHistory 写回真标题）
        val entries = positionStore.allHistory().map { e ->
            if (MediaTitleResolver.looksLikeNumericId(e.title)) {
                e.copy(title = MediaTitleResolver.resolve(activity, e.mediaId))
            } else {
                e
            }
        }
        (binding.historyList.adapter as? HistoryAdapter)?.submit(
            entries.takeIf { it.isNotEmpty() }
                ?: listOf(PlaybackPositionStore.HistoryEntry("", activity.getString(R.string.history_empty), 0L, 0L))
        )
    }

    /** Activity.onRequestPermissionsResult 的转发入口（只处理本地库读取权限；通知权限在 Activity） */
    fun onRequestPermissionsResult(requestCode: Int) {
        if (requestCode == REQ_PERMISSION) {
            // R63 E-12：改用 hasReadPermission() 判定，不再只看 grantResults.firstOrNull()。
            // Android 14（API 34）用户在授权弹窗里选"**仅部分照片**"时，系统回调的
            // grantResults 是 **DENIED**，但同时授予了 READ_MEDIA_VISUAL_USER_SELECTED
            // （见下方 hasReadPermission 的第二个分支）。原实现只看 DENIED/GRANTED，
            // 于是**不刷新列表**——用户明明已授权，界面却像没给权限，得再点一次"刷新"，
            // 属于 R45「功能在、路径不通」那一类。
            if (hasReadPermission()) loadLocalVideos()
        }
    }

    /** 撤掉未执行的防抖扫描，避免销毁后仍触发一次全量 MediaStore 查询（R65 U-4） */
    fun release() {
        searchDebounce.removeCallbacks(searchRunnable)
    }

    /** 清空边播缓存并刷新占用显示（R70：调用点就地豁免 @UnstableApi，按 R51 约定不扩 baseline） */
    @SuppressLint("UnsafeOptInUsageError")
    private fun clearCache() {
        PlaybackCache.clearAll()
        updateCacheInfo()
        Toast.makeText(activity, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
    }

    /** 已用缓存大小（SimpleCache.cacheSize 增量记账，O(1)；R70：调用点就地豁免 @UnstableApi） */
    @SuppressLint("UnsafeOptInUsageError")
    private fun updateCacheInfo() {
        val mb = PlaybackCache.currentSizeBytes() / (1024.0 * 1024.0)
        binding.cacheInfo.text = activity.getString(R.string.cache_size, mb)
    }

    /** 排序模式循环：名称 → 大小 → 时长 → 名称，按钮文字同步更新后重排 */
    private fun cycleSortMode() {
        sortMode = when (sortMode) {
            LibraryRepository.SortMode.NAME -> LibraryRepository.SortMode.SIZE
            LibraryRepository.SortMode.SIZE -> LibraryRepository.SortMode.DURATION
            LibraryRepository.SortMode.DURATION -> LibraryRepository.SortMode.NAME
        }
        binding.btnSortLocal.setText(sortModeLabelRes(sortMode))
        loadLocalVideos()
    }

    /** SortMode → 按钮文案（UI 层关注点） */
    private fun sortModeLabelRes(mode: LibraryRepository.SortMode): Int = when (mode) {
        LibraryRepository.SortMode.NAME -> R.string.local_sort_name
        LibraryRepository.SortMode.SIZE -> R.string.local_sort_size
        LibraryRepository.SortMode.DURATION -> R.string.local_sort_duration
    }

    /**
     * 本地视频读取权限（R45 修复）：此前固定申请 `READ_MEDIA_VIDEO`，而它是 API 33 才引入的——
     * 在 API 24~32 上是未知权限，`requestPermissions` 会**静默拒绝**（不弹框），
     * 于是低版本设备上本地视频库永远拉不到内容。改为按版本选择权限名。
     */
    private fun readVideoPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) {
            android.Manifest.permission.READ_MEDIA_VIDEO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasReadPermission(): Boolean {
        if (activity.checkSelfPermission(readVideoPermission()) == PackageManager.PERMISSION_GRANTED) {
            return true
        }
        // Android 14（API 34）起用户可"仅选中部分媒体"：授予的是
        // READ_MEDIA_VISUAL_USER_SELECTED，MediaStore 只返回已选中的条目——
        // 这同样算有权限，不应反复弹权限框
        return Build.VERSION.SDK_INT >= 34 &&
            activity.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun requestReadPermission() {
        activity.requestPermissions(arrayOf(readVideoPermission()), REQ_PERMISSION)
    }

    private fun loadLocalVideos() {
        // R22：搜索过滤（R34 起扫描+过滤收口 LibraryRepository）
        val query = binding.etSearchLocal.text?.toString()?.trim().orEmpty()
        val list = LibraryRepository.loadLocalVideos(activity, query)
        // 分组排序纯逻辑（R34 收口 LibraryRepository.groupAndSort，纳入测试网）
        val grouped = LibraryRepository.groupAndSort(list, sortMode)
        (binding.localList.adapter as? VideoAdapter)?.submit(grouped)
        lastGrouped = grouped // R11：缓存分组结果，本地点选整组连播时定位用
    }

    /** 本地视频点选：所在文件夹整组作为队列（按当前排序），从点选项起播 —— 组队交 Activity */
    private fun onLocalVideoClick(v: LibraryRepository.LocalVideo) {
        val group = lastGrouped.firstOrNull { it.first == v.folder }?.second ?: listOf(v)
        host.onLocalVideoSelected(v, group)
    }

    private companion object {
        /** 搜索防抖窗口（ms，2026-10-13 走查 U-4）：短于"用户以为卡死"的阈值，又足够合并连续击键 */
        const val SEARCH_DEBOUNCE_MS = 300L
        const val REQ_PERMISSION = 1001
    }
}