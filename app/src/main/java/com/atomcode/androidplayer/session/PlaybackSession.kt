package com.atomcode.androidplayer.session

import android.content.Context
import com.atomcode.androidplayer.kernel.CastKernel
import com.atomcode.androidplayer.kernel.KernelError
import com.atomcode.androidplayer.kernel.KernelFactory
import com.atomcode.androidplayer.kernel.KernelListener
import com.atomcode.androidplayer.kernel.KernelMediaSource
import com.atomcode.androidplayer.kernel.KernelPlayer
import com.atomcode.androidplayer.kernel.KernelState
import com.atomcode.androidplayer.kernel.PlaylistSelectable
import com.atomcode.androidplayer.kernel.TransferStateSelectable
import com.atomcode.androidplayer.playback.PlaybackPositionStore
import com.atomcode.androidplayer.util.MediaTitleResolver

/**
 * 播放会话层（R35 自 MainActivity 抽出，V1.3 巨石拆解第二步）：
 * - 内核生命周期（create/attach/release，含 Cast 第三内核切换）
 * - 会话状态：当前 mediaId / 队列 / 进度缓冲 / AB 循环 / 字幕记忆
 * - 持久化协作：断点读取与落盘、播放历史 meta（07 专题二）
 * - KernelListener 的会话级逻辑；UI 级回调经 [Host] 留在 Activity
 *
 * R63：**换内核前必落盘**已收进 [releaseKernel] 本身（决策见 [SessionPersistence]）——
 * playUrl / playPlaylist / castToCurrentStream / release 四条路径都经过它，
 * 所以"某个方向忘了落盘"不再是可能的。这是 R62 B3/B5/B6 各自正确却组合失效的根因。
 */
class PlaybackSession(
    private val context: Context,
    private val positionStore: PlaybackPositionStore,
    private val host: Host,
) : KernelListener {

    /** UI 级回调（Activity 实现）：控制器/抽帧/历史刷新/PiP/错误提示 */
    interface Host {
        fun onSessionStateChanged(state: KernelState)
        fun onSessionProgress(positionMs: Long, bufferedPercentage: Int)
        fun onSessionVideoSizeChanged(width: Int, height: Int, rotationDegrees: Int)
        fun onSessionError(error: KernelError)
        /** 列表切换或换源后调用：Activity 据此重绑抽帧目标、刷新历史 */
        fun onSessionMediaChanged(mediaId: String?)

        /** 新内核挂载后（prepare 之前）调用：Activity 据此挂渲染；Cast 切换不触发 */
        fun onKernelAttached(kernel: KernelPlayer)
    }

    var kernel: KernelPlayer? = null
        private set

    var currentMediaId: String? = null
        private set

    /** R74：当前媒体展示标题（历史/收藏/队列共用；随 recordHistory 解析更新） */
    var currentMediaTitle: String = ""
        private set

    /** 播放队列（R11）：UI 侧队列对话框仍需读取，故公开 */
    var currentPlaylist: List<KernelMediaSource> = emptyList()
        private set

    /** 列表切换时旧项进度的内存缓冲：transition 后 currentPosition 已指向新项，
     *  靠进度轮询的最新值在切换瞬间落盘（mediaId -> (position, duration)）。
     *  R63 C-4：语义收紧为「**待落盘队列**」——[persistCurrent] 落盘成功后即 remove，
     *  否则陈旧条目会把早已看完的媒体"复活"成有断点。
     *  R81：仅当活体读数被采信时才出队；改信缓冲时样本留着，供紧接着的第二次落盘复用
     *  （onStop = `saveProgressNow` + `releaseKernel` 连续两次落盘）。 */
    private val progressBuffer = mutableMapOf<String, Pair<Long, Long>>()

    // 外挂字幕（07 专题四）：选一次记住，下次播放自动带上；再次选择替换
    var subtitleUri: String? = null
    var subtitleMimeType: String? = null

    // R18 AB 循环：a/b 为循环区间（ms），null = 未设置；判定挂 500ms 进度轮询
    // R63 C-6：a/b 的 setter 收口 [AbLoop.shouldRemainEnabled] —— 此前 `a < b` 只在
    // UI 的 toggleLoop() 里校验一次，"开启后改 A/B 点"造出的非法区间没人管，
    // 进度判据 `positionMs >= b` 恒真 → 播放被每 500ms seekTo(a) 永久钉死。
    // 把不变量收进状态的唯一写入口，任何改点的路径都自动维持它。
    var loopPointA: Long? = null
        set(value) {
            field = value
            loopEnabled = AbLoop.shouldRemainEnabled(loopEnabled, field, loopPointB)
        }

    var loopPointB: Long? = null
        set(value) {
            field = value
            loopEnabled = AbLoop.shouldRemainEnabled(loopEnabled, loopPointA, field)
        }

    var loopEnabled = false

    // ---------- 播放入口 ----------

    /** 单项播放：断点起播 + 记历史（R74：title 为显式标题，null 时按 mediaId 解析） */
    fun playUrl(url: String, mimeType: String? = null, title: String? = null) {
        // R63 C-1：本函数原先与 R62 修过的 playPlaylist 是"同族路径"，但只有后者落了盘。
        // playUrl 缺失旧项落盘 → 播 A 到 3:00 再点历史/收藏/下载列表/示例流/自定义 URL
        // 任一入口起播 B 时，A 的断点永久丢失（落盘原只发生在 onMediaItemChanged 回调里，
        // 而该回调要等新内核 setMediaItem 成功才派发 —— 连接失败路径下必然不落盘）。
        // 现由 releaseKernel() 统一兜住（见下）。
        releaseKernel()
        attachKernel(KernelFactory.create(context))
        // 断点续播：读上次位置，>0 则从断点起播
        val startPos = positionStore.get(url)
        val source = KernelMediaSource(
            uri = url,
            mimeType = mimeType,
            startPositionMs = startPos,
            subtitleUri = subtitleUri,
            subtitleMimeType = subtitleMimeType,
            title = title,
        )
        currentPlaylist = listOf(source) // 单项列表：transition 回调统一更新 currentMediaId
        // MediaController 连接 Service 是异步的，kernel 内部已做 pending 暂存，UI 层无需感知
        kernel?.prepare(source)
        kernel?.play()
        recordHistory(url, title)
    }

    /** 建立队列并起播（本地文件夹整组连播的入口） */
    fun playPlaylist(sources: List<KernelMediaSource>, startIndex: Int) {
        // R62：预写 currentMediaId 前先为旧项落盘 + 重置 AB——旧实现直接覆盖，随后的
        // onMediaItemChanged 会把预写值当"新旧同项"：旧项缓冲无人落盘、
        // R57 的 AB 跨项重置守卫（source.uri != currentMediaId）被预写绕过
        // R63：落盘部分已收进 releaseKernel()（下一行），这里只留 AB 决策
        if (SessionPersistence.isSourceChange(currentMediaId, sources.getOrNull(startIndex)?.uri)) {
            loopPointA = null
            loopPointB = null
            loopEnabled = false
        }
        releaseKernel()
        attachKernel(KernelFactory.create(context))
        currentPlaylist = sources
        currentMediaId = sources.getOrNull(startIndex)?.uri // transition 回调会再校准
        val k = kernel ?: return
        val ps = k as? PlaylistSelectable
        if (ps != null) {
            ps.setPlaylist(sources, startIndex)
        } else {
            // 内核无列表能力（理论不可达：双内核均已实现），退化为单项播放
            sources.getOrNull(startIndex)?.let {
                k.prepare(it)
                k.play()
                recordHistory(it.uri, it.title)
            }
        }
    }

    /** Cast 切换（R15）：本地内核释放，挂 CastKernel 重投当前网络流（带断点）。
     *  渲染在接收端，notifyUi=false 不触发本地渲染钩子。
     *  R59：本地内核支持状态导出且队列全部为网络流时，走官方 PlayerTransferState
     *  整体转移（timeline/位置/速度/轨道全带，连播中投屏不再退化成单项重投）；
     *  否则回退断点重投。混合队列（含本地项）不转移——接收端播不了 content://。 */
    @androidx.media3.common.util.UnstableApi
    fun castToCurrentStream(uri: String) {
        val exported = (kernel as? TransferStateSelectable)?.exportTransferState()
            ?.takeIf { state -> state.mediaItems.all { it.localConfiguration?.uri?.scheme in setOf("http", "https") } }
        // 转移导出后、释放旧内核前先把实时进度落盘——投屏不走 Activity 生命周期，
        // fallback 路径取 positionStore 的旧值会丢整段未落盘进度（缓冲只在内存）。
        // R63：已由 releaseKernel() 统一兜住（原为 R62 B3 的显式调用）。
        releaseKernel()
        val castKernel = CastKernel(context)
        attachKernel(castKernel, notifyUi = false)
        // 2026-11-08 R67：原判定写作 `if (!transferred || exported == null)`，
        // 而 `transferred` 的定义本身就蕴含 `exported != null`，于是第二个析取项**恒为 false**
        // （编译器告警 "Condition is always 'false'"）。改成把空判放在前面 —— 语义完全一致
        // （两条短路路径都进 fallback），但 else 分支拿到 exported 的非空智能转换，
        // 顺带把 `exported.mediaItems` 处的可空解引用风险显式化。
        val transferred = exported != null &&
            (castKernel as? TransferStateSelectable)?.importTransferState(exported) == true
        if (exported == null || !transferred) {
            // fallback：无可转移状态（未播放/混合队列/内核不支持）→ 断点重投当前流
            kernel?.prepare(
                KernelMediaSource(
                    uri = uri,
                    startPositionMs = positionStore.get(uri),
                )
            )
        } else {
            // R63 C-2 根因侧修复：让 currentPlaylist 与 CastPlayer 的 timeline **同源**。
            // 此前它从不更新，于是 CastKernel 派发的 onMediaItemChanged(远端下标) 拿到的是
            // 切 Cast 前的本地列表——两个 index 空间不同源。当前"能对上"是巧合：
            // playUrl 总把队列重置为单项、playPlaylist 只组装 content:// 列表，
            // 所以"多条 http 队列"构造不出来。一旦做网络剧集连播立刻变成 P0 级错写。
            // currentMediaId 不动：转移保留了当前项，它此刻仍是对的。
            val remote = exported.mediaItems.mapNotNull { item ->
                item.localConfiguration?.uri?.toString()?.let { KernelMediaSource(uri = it) }
            }
            if (remote.isNotEmpty()) currentPlaylist = remote
        }
    }

    // ---------- 内核管理 ----------

    /** 挂载新内核并绑定本会话为监听器（playUrl/playPlaylist/cast 共用入口）；
     *  notifyUi=false 用于 Cast 切换（渲染在接收端，不走本地渲染钩子） */
    private fun attachKernel(k: KernelPlayer, notifyUi: Boolean = true) {
        k.setListener(this)
        kernel = k
        if (notifyUi) host.onKernelAttached(k)
    }

    /**
     * R63 C-1/C-3：释放内核前**无条件**落盘当前项。
     *
     * 这是本轮最重要的结构性改动。playUrl / playPlaylist / castToCurrentStream /
     * [release] 四条换内核路径全部经过本方法，于是"换内核前必落盘"不再是
     * 散落在各调用点的纪律，而是会话层无法绕过的契约——
     * R62 漏网（B3 只补进入侧、C-1 的 playUrl 入口漏）正是因为它当时是纪律。
     *
     * 落盘位置由 [SessionPersistence.choosePersistPosition] 决策：读不到位置就**不写**
     * （绝不把"没读到"翻译成"清掉断点"）。
     */
    fun releaseKernel() {
        persistCurrent()
        kernel?.release()
        kernel = null
    }

    /**
     * 把当前项进度落盘并（视来源）出队内存缓冲。
     *
     * 成功落盘后 `progressBuffer.remove` —— R63 C-4：缓冲此前只写不清，
     * 一旦按"活体优先"决策，陈旧条目会把早已看完的媒体"复活"成有断点。
     *
     * R81：**只有活体被采信时才出队**。onStop 是连续两次落盘
     * （`saveProgressNow()` + 紧接的 `releaseKernel()` 各调一次本方法），
     * 若活体陈旧、改信缓冲时顺手把样本删掉，第二次落盘就拿不到它，
     * 只能退回那份陈旧活体读数——落盘结果又被打回起播瞬间（R64 挂账 2）。
     */
    private fun persistCurrent() {
        val id = currentMediaId ?: return
        val k = kernel
        val buffered = progressBuffer[id]
        val chosen = SessionPersistence.resolvePersistPosition(
            livePosMs = k?.currentPositionMs ?: 0L,
            liveDurationMs = k?.durationMs ?: 0L,
            bufferedPosMs = buffered?.first ?: 0L,
            bufferedDurationMs = buffered?.second ?: 0L,
        ) ?: return // 读不到有效位置：保持既有记录不动
        positionStore.save(id, chosen.positionMs, chosen.durationMs)
        if (chosen.source == SessionPersistence.PersistSource.LIVE) progressBuffer.remove(id)
    }

    /** 退出前落盘当前进度（07 专题二：onStop 节点保存 currentPosition）。
     *  R63 C-5：改走 [persistCurrent]——原实现直接 `positionStore.save(mediaId, pos, dur)`，
     *  绕过了"pos <= 0 是删除语义"这道闸，在内核已连上但尚未 seek 到 startPos 的窗口内
     *  （dur > 0 而 pos == 0）会误删已有断点。 */
    fun saveProgressNow() {
        persistCurrent()
    }

    /**
     * R56：后台返回重连。onStop 释放内核（后台继续播交系统媒体通知模型）后，
     * 回前台经 onStart 调用本方法——有未完内容则重建内核并从断点起播，
     * 消除 Home 返回后画面黑、控制全失效。幂等：内核仍在（小窗/Cast 模式未释放）即短路。
     */
    fun resumeIfNeeded() {
        if (kernel != null) return
        val id = currentMediaId ?: return
        val idx = currentPlaylist.indexOfFirst { it.uri == id }
        if (idx >= 0 && currentPlaylist.size > 1) {
            // R62：KernelMediaSource.startPositionMs 创建时冻结，队列项里永远是旧值/0——
            // 重建前把 store 最新断点回写到当前项，否则恢复后连播必从头起播
            val savedPos = positionStore.get(id)
            val updated = currentPlaylist.toMutableList()
            updated[idx] = updated[idx].copy(startPositionMs = savedPos)
            playPlaylist(updated, idx) // 连播中：整队列重建，落回断点位
        } else {
            playUrl(id) // 单项：断点起播（positionStore 已由 saveProgressNow 落盘）
        }
    }

    /** 全量释放（onDestroy 兜底，幂等） */
    fun release() {
        releaseKernel()
        progressBuffer.clear()
    }

    // ---------- 持久化协作 ----------
    // （AB 循环字段为公开 var，Activity 直接读写；判定逻辑在 onProgressChanged）

    /** 播放历史：记标题与最后观看时间（R74：标题优先显式标题 → MediaStore 显示名 → URI 末段） */
    private fun recordHistory(mediaId: String, preferredTitle: String? = null) {
        val title = MediaTitleResolver.resolve(context, mediaId, preferredTitle)
        currentMediaTitle = title
        positionStore.saveMeta(mediaId, title)
        host.onSessionMediaChanged(mediaId)
    }

    // ---------- KernelListener：会话级逻辑 + UI 回调 ----------

    override fun onStateChanged(state: KernelState) {
        if (state == KernelState.ENDED) {
            // 播完：store.save 会按 >95% 规则清记录，这里显式清一次兜底。
            // 列表模式且还有下一项时不清（中间项的 AUTO 切换不该清当前项记录）
            val ps = kernel as? PlaylistSelectable
            val hasMore = ps != null && ps.currentIndex < ps.itemCount - 1
            if (!hasMore) {
                currentMediaId?.let { positionStore.clear(it) }
            }
        }
        host.onSessionStateChanged(state)
    }

    override fun onProgressChanged(positionMs: Long, bufferedPercentage: Int) {
        // R14：轮询值进内存缓冲，列表切换瞬间据此落盘旧项断点
        currentMediaId?.let { id ->
            progressBuffer[id] = positionMs to (kernel?.durationMs ?: 0L)
        }
        // R63 E-03：周期落盘。此前小窗/Cast 存活期间**一个落盘点都没有**——
        // onStop 早退、onDestroy 只在"划任务"时走，而 LMK/OEM 后台回收**不调 onDestroy**，
        // 于是整段进度只在内存里蒸发，且该条目因 allHistory() 过滤 pos<=0 直接从
        // 播放历史列表消失。节流而非每次都写：每次都 save 意味着每 500ms 一次
        // SharedPreferences 落盘。位置读数仍走 choosePersistPosition（pos=0 不写）。
        maybePersistPeriodically(positionMs)
        // R18：A-B 循环判定（轮询粒度 500ms，B 点最多越界半秒，预览场景可接受）
        // R63 C-6：判定收口 [AbLoop.shouldTriggerSeek]（内含 `a < b` 兜底）
        if (AbLoop.shouldTriggerSeek(loopEnabled, loopPointA, loopPointB, positionMs)) {
            kernel?.seekTo(loopPointA!!)
        }
        host.onSessionProgress(positionMs, bufferedPercentage)
    }

    /** 周期落盘的节流状态（上次落盘时刻与位置） */
    private var lastPeriodicAtMs = 0L
    private var lastPeriodicPosMs = -1L

    private fun maybePersistPeriodically(positionMs: Long) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!SessionPersistence.shouldPeriodicPersist(
                nowMs = now,
                lastPersistedAtMs = lastPeriodicAtMs,
                lastPersistedPosMs = lastPeriodicPosMs,
                currentPosMs = positionMs,
            )
        ) return
        persistCurrent()
        lastPeriodicAtMs = now
        lastPeriodicPosMs = positionMs
    }

    override fun onVideoSizeChanged(width: Int, height: Int, rotationDegrees: Int) {
        host.onSessionVideoSizeChanged(width, height, rotationDegrees)
    }

    override fun onMediaItemChanged(index: Int) {
        // R11 列表切换：先落盘旧项断点，再更新当前项与历史记录
        val oldId = currentMediaId
        if (oldId != null) {
            // pos>0 才落盘：0 只代表"本会话没积累到旧项进度"（如刚续播就切走），
            // 绝不该据此删掉旧项此前保存的断点；完成态清理由 onStateChanged(ENDED) 负责。
            progressBuffer[oldId]?.let { (pos, dur) ->
                if (pos > 0) positionStore.save(oldId, pos, dur)
            }
        }
        val source = currentPlaylist.getOrNull(index)
        if (source == null) {
            // R63 C-2：原实现是静默 `return`，而这是 P0 级数据错写的出口——
            // 越界意味着内核 timeline 与 currentPlaylist 失同步（Cast 转移后由远端遥控
            // 切到队列外的项）。若什么都不做，currentMediaId 仍指向旧项但播的是新项，
            // 随后的 saveProgressNow 会把**新项的进度写到旧项的 key 上**。
            // 上方已把旧项缓冲落盘，这里清掉映射与缓冲：
            // 没有 uri 就无法为新项落盘（宁可不给断点，也不能错写到别的 id 上）。
            oldId?.let { progressBuffer.remove(it) }
            currentMediaId = null
            currentMediaTitle = ""
            return
        }
        // R57：AB 循环跨项重置——A/B 点绑定旧项的时间轴，残留到新项会形成错误循环区间
        //（UI 面板的开关状态随 onStateChanged 广播自然回正）
        if (source.uri != currentMediaId) {
            loopPointA = null
            loopPointB = null
            loopEnabled = false
        }
        currentMediaId = source.uri
        recordHistory(source.uri, source.title)
    }

    override fun onError(error: KernelError) {
        host.onSessionError(error)
    }
}
