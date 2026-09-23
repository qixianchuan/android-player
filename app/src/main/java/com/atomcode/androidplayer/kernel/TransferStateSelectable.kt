package com.atomcode.androidplayer.kernel

import androidx.media3.common.PlayerTransferState
import androidx.media3.common.util.UnstableApi

/**
 * 可选扩展接口：官方播放状态转移（R59，Media3 1.11+ `PlayerTransferState`）。
 *
 * 能力探测 pattern（全项目第六次验证）：能导出/导入完整播放状态（timeline、
 * 位置、playWhenReady、倍速、轨道选择参数）的内核才参与"内核切换时的状态转移"。
 *
 * 与断点重投的区别：断点只恢复"当前项 + 位置"；转移恢复**整个队列与全部播放参数**
 * ——连播中投屏不再退化为单项重投。
 *
 * 语义约定：
 * - `exportTransferState` 由**即将被释放/暂停的源内核**调用（快照只读）；
 * - `importTransferState` 由**新内核**调用，内部需完成状态恢复 + prepare；
 * - 返回 false（不支持/目标未就绪）时调用方回退到断点重投路径。
 */
@UnstableApi
interface TransferStateSelectable {

    /** 快照当前完整播放状态；无可转移状态（未播放/连接未就绪）返回 null */
    fun exportTransferState(): PlayerTransferState?

    /** 恢复状态到本内核并 prepare；返回是否成功（调用方据此决定是否回退） */
    fun importTransferState(state: PlayerTransferState): Boolean
}
