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

/**
 * 播放会话层（R35 自 MainActivity 抽出，V1.3 巨石拆解第二步）：
 * - 内核生命周期（create/attach/release，含 Cast 第三内核切换）
 * - 会话状态：当前 mediaId / 队列 / 进度缓冲 / AB 循环 / 字幕记忆
 * - 持久化协作：断点读取与落盘、播放历史 meta（07 专题二）
 * - KernelListener 的会话级逻辑；UI 级回调经 [Host] 留在 Activity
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

    /** 播放队列（R11）：UI 侧队列对话框仍需读取，故公开 */
    var currentPlaylist: List<KernelMediaSource> = emptyList()
        private set

    /** 列表切换时旧项进度的内存缓冲：transition 后 currentPosition 已指向新项，
     *  靠进度轮询的最新值在切换瞬间落盘（mediaId -> (position, duration)） */
    private val progressBuffer = mutableMapOf<String, Pair<Long, Long>>()

    // 外挂字幕（07 专题四）：选一次记住，下次播放自动带上；再次选择替换
    var subtitleUri: String? = null
    var subtitleMimeType: String? = null

    // R18 AB 循环：a/b 为循环区间（ms），null = 未设置；判定挂 500ms 进度轮询
    var loopPointA: Long? = null
    var loopPointB: Long? = null
    var loopEnabled = false

    // ---------- 播放入口 ----------

    /** 单项播放：断点起播 + 记历史 */
    fun playUrl(url: String, mimeType: String? = null) {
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
        )
        currentPlaylist = listOf(source) // 单项列表：transition 回调统一更新 currentMediaId
        // MediaController 连接 Service 是异步的，kernel 内部已做 pending 暂存，UI 层无需感知
        kernel?.prepare(source)
        kernel?.play()
        recordHistory(url)
    }

    /** 建立队列并起播（本地文件夹整组连播的入口） */
    fun playPlaylist(sources: List<KernelMediaSource>, startIndex: Int) {
        // R62：先为旧项落盘再预写 currentMediaId——旧实现直接覆盖，随后的
        // onMediaItemChanged 会把预写值当"新旧同项"：旧项缓冲无人落盘、
        // R57 的 AB 跨项重置守卫（source.uri != currentMediaId）被预写绕过
        val oldId = currentMediaId
        if (oldId != null && oldId != sources.getOrNull(startIndex)?.uri) {
            progressBuffer[oldId]?.let { (pos, dur) ->
                if (pos > 0) positionStore.save(oldId, pos, dur)
            }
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
                recordHistory(it.uri)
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
        // R62：转移导出后、释放旧内核前先把实时进度落盘——投屏不走 Activity 生命周期，
        // fallback 路径取 positionStore 的旧值会丢整段未落盘进度（缓冲只在内存）
        saveProgressNow()
        releaseKernel()
        val castKernel = CastKernel(context)
        attachKernel(castKernel, notifyUi = false)
        val transferred = exported != null &&
            (castKernel as? TransferStateSelectable)?.importTransferState(exported) == true
        if (!transferred) {
            // fallback：无可转移状态（未播放/混合队列/内核不支持）→ 断点重投当前流
            kernel?.prepare(
                KernelMediaSource(
                    uri = uri,
                    startPositionMs = positionStore.get(uri),
                )
            )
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

    fun releaseKernel() {
        kernel?.release()
        kernel = null
    }

    /** 退出前落盘当前进度（07 专题二：onStop 节点保存 currentPosition） */
    fun saveProgressNow() {
        val k = kernel ?: return
        val mediaId = currentMediaId ?: return
        positionStore.save(mediaId, k.currentPositionMs, k.durationMs)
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

    /** 播放历史：记标题与最后观看时间（title 取 URI 末段，07 专题二主键=mediaId） */
    private fun recordHistory(mediaId: String) {
        positionStore.saveMeta(mediaId, mediaId.substringAfterLast('/').ifBlank { mediaId })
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
        // R18：A-B 循环判定（轮询粒度 500ms，B 点最多越界半秒，预览场景可接受）
        val a = loopPointA
        val b = loopPointB
        if (loopEnabled && a != null && b != null && positionMs >= b) {
            kernel?.seekTo(a)
        }
        host.onSessionProgress(positionMs, bufferedPercentage)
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
        val source = currentPlaylist.getOrNull(index) ?: return
        // R57：AB 循环跨项重置——A/B 点绑定旧项的时间轴，残留到新项会形成错误循环区间
        //（UI 面板的开关状态随 onStateChanged 广播自然回正）
        if (source.uri != currentMediaId) {
            loopPointA = null
            loopPointB = null
            loopEnabled = false
        }
        currentMediaId = source.uri
        recordHistory(source.uri)
    }

    override fun onError(error: KernelError) {
        host.onSessionError(error)
    }
}
