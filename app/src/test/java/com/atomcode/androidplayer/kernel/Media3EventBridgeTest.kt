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
            RuntimeException("not an io failure"), // 非 IOException cause
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        )
        val result = Media3EventBridge.translateError(error) { fail("未知错误不应触发直播自愈") }
        assertEquals(KernelError.Category.UNKNOWN, result.category)
    }

    private fun fail(message: String): Nothing = throw AssertionError(message)
}
