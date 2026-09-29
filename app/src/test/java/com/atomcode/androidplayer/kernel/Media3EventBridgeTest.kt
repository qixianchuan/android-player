package com.atomcode.androidplayer.kernel

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.BehindLiveWindowException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R25：Media3EventBridge 纯逻辑单测（无 Android 依赖，CI 可跑）。
 * 覆盖：状态映射全分支、直播自愈回调、错误分类学（iPlayer 分类学落地验证）。
 */
@OptIn(UnstableApi::class)
class Media3EventBridgeTest {

    @Test
    fun `stateOf maps all playback states`() {
        assertEquals(KernelState.IDLE, Media3EventBridge.stateOf(Player.STATE_IDLE, false))
        assertEquals(KernelState.BUFFERING, Media3EventBridge.stateOf(Player.STATE_BUFFERING, true))
        assertEquals(KernelState.BUFFERING, Media3EventBridge.stateOf(Player.STATE_BUFFERING, false))
        assertEquals(KernelState.PLAYING, Media3EventBridge.stateOf(Player.STATE_READY, true))
        assertEquals(KernelState.PAUSED, Media3EventBridge.stateOf(Player.STATE_READY, false))
        assertEquals(KernelState.ENDED, Media3EventBridge.stateOf(Player.STATE_ENDED, false))
    }

    @Test
    fun `translateError triggers live window recovery`() {
        var recovered = false
        val error = PlaybackException(
            "behind window",
            BehindLiveWindowException(),
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        )
        val result = Media3EventBridge.translateError(error) { recovered = true }
        assertTrue("自愈回调必须被调用", recovered)
        assertEquals(KernelError.Category.PROTOCOL, result.category)
    }

    @Test
    fun `translateError maps io causes to network category`() {
        val error = PlaybackException(
            "timeout",
            java.io.IOException("network down"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        val result = Media3EventBridge.translateError(error) { fail("IO 错误不应触发直播自愈") }
        assertEquals(KernelError.Category.NETWORK, result.category)
    }

    @Test
    fun `translateError maps decode error codes to decode category`() {
        val error = PlaybackException("decode", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        val result = Media3EventBridge.translateError(error) { fail("解码错误不应触发直播自愈") }
        assertEquals(KernelError.Category.DECODE, result.category)
    }

    @Test
    fun `translateError maps manifest parsing errors to protocol category`() {
        val error = PlaybackException(
            "manifest",
            null,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        )
        val result = Media3EventBridge.translateError(error) { fail("清单解析错误不应触发直播自愈") }
        assertEquals(KernelError.Category.PROTOCOL, result.category)
    }

    @Test
    fun `translateError maps unrecognized errors to unknown category`() {
        val error = PlaybackException(
            "whatever",
            RuntimeException("not an io failure"), // 无 IOException cause
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        )
        val result = Media3EventBridge.translateError(error) { fail("未知错误不应触发自愈") }
        assertEquals(KernelError.Category.UNKNOWN, result.category)
    }

    /**
     * R63 B-13：把删掉的那条死分支的**意图**钉在这里。
     *
     * 原 `translateError` 链尾有一条 `ERROR_CODE_IO_UNSPECIFIED -> NETWORK` 分支，
     * 但它永远不可达——`isNetworkCause` 在链中更早处已命中（IO_UNSPECIFIED 必然带
     * IOException cause）。即"恰好对"的死代码。删掉死分支后由本用例承担回归守卫：
     * 若将来某版本 IO_UNSPECIFIED 不再携带 IOException cause，本用例会红成 UNKNOWN，
     * 从而提醒在 translateError 里补回分支——比留一条永不执行的分支安全。
     */
    @Test
    fun `io unspecified with ioexception cause is network`() {
        val error = PlaybackException(
            "io",
            java.io.IOException("connection reset"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val result = Media3EventBridge.translateError(error) { fail("I/O 错误不应触发自愈") }
        assertEquals(KernelError.Category.NETWORK, result.category)
    }

    /** 承重的反向用例：没有 IOException cause 的 IO_UNSPECIFIED 落到 UNKNOWN，
     *  正是上面那条守卫赖以成立的前提（也是死分支当初"恰好对"的原因）。 */
    @Test
    fun `io unspecified without ioexception cause falls to unknown`() {
        val error = PlaybackException(
            "io-no-cause",
            null,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val result = Media3EventBridge.translateError(error) { fail("不应触发自愈") }
        assertEquals(KernelError.Category.UNKNOWN, result.category)
    }

    /**
     * R63 B-13 附注：投屏侧把**所有**错误一律归 NETWORK（含接收端解码失败、DRM 不支持），
     * 故 `KernelError.Category.UNSUPPORTED` 在默认 media3 构建上不可达
     * （translateError 从不产出它，只有 ijk 产出）。这里显式记下该事实，
     * 免得下一个人以为"UNSUPPORTED 分类怎么永远不出现在日志里"是 bug。
     */
    @Test
    fun `unsupported category is only produced by ijk not by media3 bridge`() {
        val error = PlaybackException(
            "something",
            RuntimeException("x"),
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        )
        val result = Media3EventBridge.translateError(error) { fail("不应触发自愈") }
        assertTrue(
            "media3 侧 translateError 不产出 UNSUPPORTED（实际 ${result.category}）",
            result.category != KernelError.Category.UNSUPPORTED,
        )
    }

    private fun fail(message: String): Nothing = throw AssertionError(message)
}
