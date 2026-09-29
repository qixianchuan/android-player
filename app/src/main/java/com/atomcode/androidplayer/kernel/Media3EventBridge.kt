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
            // R63 B-13：原先此处有一条 ERROR_CODE_IO_UNSPECIFIED -> NETWORK 分支，
            // 但它在链尾、永远不可达——上面第 2 条 isNetworkCause 已先命中
            // （ERROR_CODE_IO_UNSPECIFIED 按 media3 定义必然携带 IOException cause）。
            // 即"恰好对"的死代码：意图对、但由一条与它无关的分支顺带覆盖了。
            // 处理：删掉死分支，把意图写成注释由 Media3EventBridgeTest 显式钉住
            // （见 "io unspecified with ioexception cause is network" 用例）。
            // 若将来某版本 IO_UNSPECIFIED 不带 IOException cause，那条用例会红并
            // 提醒在此补分支——这比留一条永不执行的分支更安全。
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
