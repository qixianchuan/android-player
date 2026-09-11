package com.atomcode.androidplayer.kernel

import android.content.Context

/**
 * 内核工厂（V0.4 起播放运行在 PlaybackService，Activity 经 MediaController 驱动）。
 * 将来切换/并存 ijk 内核时只改这里。
 */
object KernelFactory {
    fun create(context: Context): KernelPlayer = Media3ControllerKernel(context)
}
