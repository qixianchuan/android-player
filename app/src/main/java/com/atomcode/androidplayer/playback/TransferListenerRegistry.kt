package com.atomcode.androidplayer.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener

/**
 * [TransferListener] 注册表 —— 承载 R63 C-10 的**正确**语义，供
 * [OfflineFirstDataSource] 在每次 `open()` 换 delegate 时重挂 listener。
 *
 * ## 为什么单独抽出来
 * 原实现把这个逻辑内联在 `OfflineFirstDataSource` 里，于是 R63 收尾复核（V-11）
 * 想验证"listener 到底该 open 级还是实例级"时，只能靠读字节码推，
 * 拿不到可执行的回归测试。抽成纯对象后：
 * - 语义由 [org.junit.Test] 锁死，改错立刻红；
 * - 语义与 Media3 的 [androidx.media3.datasource.BaseDataSource] 一一对应，可逐条比对。
 *
 * ## 语义（依据 `javap -p -c media3-datasource-1.11.0` 的 BaseDataSource）
 * 1. **实例级存储、跨 open/close 存活** ——
 *    `BaseDataSource.close()` 的字节码里 `listeners` 字段一次都没出现，
 *    即官方 close 不清 listener。
 * 2. **add 时去重** —— `BaseDataSource.addTransferListener` 有
 *    `listeners.contains()` 判断 + `listenerCount` 计数，
 *    去重只在该实例会被反复 add 时才有意义。
 * 3. **open 时全量重挂** —— 本类 `open()` 每次新建 delegate，
 *    故把所有已注册 listener 逐个挂到新 delegate 上；
 *    上游 `addTransferListener` 自带去重，所以**不会**造成回调翻倍。
 */
@UnstableApi
class TransferListenerRegistry {

    private val listeners = mutableListOf<TransferListener>()

    /** 已注册 listener 数量（测试可见；生产代码不需要） */
    val size: Int get() = listeners.size

    /** 实例级注册，与 `BaseDataSource.addTransferListener` 同语义：重复 add 直接忽略 */
    fun add(transferListener: TransferListener) {
        if (!listeners.contains(transferListener)) {
            listeners.add(transferListener)
        }
    }

    /**
     * 把全部已注册 listener 挂到新建的 [delegate] 上。
     * 必须在 `delegate.open()` **之前**调用（与上游一致：listener 先挂，事件才有接收者）。
     */
    fun attachTo(delegate: DataSource) {
        listeners.forEach { delegate.addTransferListener(it) }
    }
}