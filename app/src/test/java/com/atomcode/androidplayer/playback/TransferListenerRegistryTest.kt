package com.atomcode.androidplayer.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * R63 C-10 / V-11 回归测试 —— 把"`TransferListener` 是实例级还是 open 级订阅"锁死。
 *
 * 背景：本轮先按错误前提（open 级）加了"挂载后清空"的修法，
 * 收尾复核 V-11 时用 `javap -p -c BaseDataSource` 查出**前提本身是错的**，
 * 于是原修法被推翻（详见 `OfflineFirstDataSource` 的 C-10 改判注释）。
 *
 * 本测试的定位：**把框架语义钉在这里**，避免下次又凭印象改一遍。
 * 每条断言都对应 [BaseDataSource] 字节码里的一处事实，注释里标了行号来源。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransferListenerRegistryTest {

    /**
     * 只计数，不需要实现 TransferListener 的全部方法 —— 用 BaseDataSource 子类接收。
     *
     * 关键点：`open()` 必须调 `transferStarted(dataSpec)`。
     * `BaseDataSource.transferStarted` 的字节码第 0~2 行就是
     * `this.dataSpec = arg;`（private 字段，外部无 setter），
     * 而 `bytesTransferred(int)` 第一行是 `Util.castNonNull(this.dataSpec)`，
     * 不走 transferStarted 就 NPE —— 这是本测试写第一版时踩的坑。
     */
    private class CountingDataSource : BaseDataSource(false) {
        var opened = false
            private set

        /** BaseDataSource.bytesTransferred 是 protected，包一层对外触发（模拟真读了一批字节） */
        fun fireBytesTransferred(count: Int) = bytesTransferred(count)

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec) // 与真实 open 一致：先广播 initializing
            transferStarted(dataSpec)     // 这一步顺便设了 dataSpec 字段
            opened = true
            return 0L
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
        override fun getUri() = null
        override fun getResponseHeaders(): MutableMap<String, MutableList<String>> = mutableMapOf()
        override fun close() { opened = false }
    }

    /**
     * 只计数。方法签名照 `javap androidx.media3.datasource.TransferListener` 实抄，
     * 不靠记忆 —— 这轮已经因为凭印象写错签名编译失败过一次（E-11 同类错误的变体）。
     */
    private class RecordingListener : TransferListener {
        val bytesTransferred = AtomicInteger()
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, totalLoadLengthExpected: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, totalLoadLengthExpected: Boolean) {}
        override fun onBytesTransferred(
            source: DataSource,
            dataSpec: DataSpec,
            totalLoadLengthExpected: Boolean,
            bytesTransferred: Int,
        ) {
            this.bytesTransferred.addAndGet(bytesTransferred)
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, totalLoadLengthExpected: Boolean) {}
    }

    @Test
    fun `add 同一个 listener 两次只注册一次`() {
        // 依据：BaseDataSource.addTransferListener 字节码 `listeners.contains()` 后再 add
        val registry = TransferListenerRegistry()
        val listener = RecordingListener()
        registry.add(listener)
        registry.add(listener)
        assertEquals(1, registry.size)
    }

    @Test
    fun `attachTo 后新 delegate 能收到 bytesTransferred 回调`() {
        // 证明"重挂"真的通：挂上去 + open + 触发 bytesTransferred → 计数 +1
        val registry = TransferListenerRegistry()
        val listener = RecordingListener()
        registry.add(listener)

        val delegate = CountingDataSource()
        registry.attachTo(delegate)
        delegate.open(DataSpec(Uri.parse("http://example.com/a.mp4")))
        delegate.fireBytesTransferred(1)

        assertTrue(delegate.opened)
        assertEquals(1, listener.bytesTransferred.get())
    }

    /**
     * 回归核心：**第二次 open 换了 delegate 之后，回调必须还在**。
     *
     * 这条在原修法（挂载后 `pendingListeners.clear()`）下**必然失败**——
     * 第二次 `attachTo` 拿到的空列表，新 delegate 收不到任何 listener，
     * seek / retry 之后的 `onBytesTransferred` 静默消失。
     */
    @Test
    fun `换 delegate 重新 attach 后回调不丢失（原修法的回归用例）`() {
        val registry = TransferListenerRegistry()
        val listener = RecordingListener()
        registry.add(listener)

        val first = CountingDataSource()
        registry.attachTo(first)
        first.open(DataSpec(Uri.parse("http://example.com/a.mp4")))
        first.fireBytesTransferred(10)
        first.close()

        // 模拟 seek/retry：同一实例第二次 open，delegate 是新对象
        val second = CountingDataSource()
        registry.attachTo(second)
        second.open(DataSpec(Uri.parse("http://example.com/a.mp4")))
        second.fireBytesTransferred(5)

        assertEquals(1, registry.size)
        assertEquals(15, listener.bytesTransferred.get())
    }

    /**
     * 与框架一致性对照：我们的注册表与 `BaseDataSource` 行为对齐，
     * 即重复 add 不会让回调翻倍（框架 `contains()` 去重挡住了）。
     */
    @Test
    fun `重复 attachTo 不会让同一 listener 回调翻倍`() {
        val registry = TransferListenerRegistry()
        val listener = RecordingListener()
        registry.add(listener)
        registry.add(listener)

        val delegate = CountingDataSource()
        registry.attachTo(delegate)
        registry.attachTo(delegate)   // 框架自身的 addTransferListener 会去重
        delegate.open(DataSpec(Uri.parse("http://example.com/a.mp4")))
        delegate.fireBytesTransferred(3)

        assertSame(listener, listener)
        assertEquals(3, listener.bytesTransferred.get())
    }
}