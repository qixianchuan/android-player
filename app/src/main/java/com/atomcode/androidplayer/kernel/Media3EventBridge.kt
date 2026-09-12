package com.atomcode.androidplayer.kernel

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.source.BehindLiveWindowException

/**
 * Media3 系内核共用的事件翻译桥（Media3ControllerKernel 使用）：
 * - ExoPlayer 状态 → KernelState（playWhenReady 模型，R3 结论）
 * - PlaybackException → 结构化 KernelError（iPlayer 错误分类学，06 草案）
 */
object Media3EventBridge {

    fun stateOf(playbackState: Int, playWhenReady: Boolean): KernelState = when (playbackState) {
        Player.STATE_IDLE -> KernelState.IDLE
        Player.STATE_BUFFERING -> KernelState.BUFFERING
        Player.STATE_READY -> if (playWhenReady) KernelState.PLAYING else KernelState.PAUSED
        Player.STATE_ENDED -> KernelState.ENDED
        else -> KernelState.IDLE
    }

    fun translateError(error: PlaybackException, onBehindLiveWindow: () -> Unit): KernelError {
        val cause = error.cause
        return when {
            // R25 单测修正：BehindLiveWindowException 是 IOException 子类，
            // 必须先于网络判断，否则自愈分支永不可达（V0.3 起的真 bug，单测首杀）
            cause is BehindLiveWindowException -> {
                // 直播落后窗口：官方推荐重新 prepare 回到最新窗口
                onBehindLiveWindow()
                KernelError(KernelError.Category.PROTOCOL, error.errorCode, "behind live window, recovered")
            }
            isNetworkCause(cause) ->
                KernelError(KernelError.Category.NETWORK, error.errorCode, error.message)
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                KernelError(KernelError.Category.DECODE, error.errorCode, error.message)
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                KernelError(KernelError.Category.PROTOCOL, error.errorCode, error.message)
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                KernelError(KernelError.Category.NETWORK, error.errorCode, error.message)
            else -> KernelError(KernelError.Category.UNKNOWN, error.errorCode, error.message)
        }
    }

    private fun isNetworkCause(cause: Throwable?): Boolean {
        var c: Throwable? = cause
        while (c != null) {
            if (c is java.io.IOException) return true
            c = c.cause
        }
        return false
    }
}
