package com.atomcode.androidplayer.kernel

import android.content.Context

/**
 * 内核工厂（V0.4 起播放运行在 PlaybackService，Activity 经 MediaController 驱动）。
 * V0.5：加 ijk 第二内核，编译期开关切换（06 草案 §五：换内核只改工厂一处）。
 */
object KernelFactory {

    /** 内核选择：true = Media3（主，支持后台 Service/断点/PiP 全家桶）；false = ijk（本地直连） */
    const val USE_MEDIA3 = true

    fun create(context: Context): KernelPlayer =
        if (USE_MEDIA3) Media3ControllerKernel(context) else IjkPlayerKernel(context)
}
