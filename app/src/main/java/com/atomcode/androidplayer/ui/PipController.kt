package com.atomcode.androidplayer.ui

import android.app.Activity

/**
 * 画中画 PiP 参数控制器（R38 自 MainActivity 抽出，V1.3 架构健康续）：
 * - 能力探测（supportsPip：版本 + FEATURE_PICTURE_IN_PICTURE）
 * - autoEnterEnabled 参数计算与下发（07 专题三坑：要随播放参数变化尽早更新）
 *
 * 小窗（floatMode）下禁用 PiP 自动进入（两者互斥），floatMode 由 Activity 从
 * FloatWindowController 读后传入——PiP 不反向依赖小窗控制器。
 * `onPictureInPictureModeChanged` 回调本身是 Activity 生命周期方法，留在 Activity，
 * 只负责 UI 显隐；参数计算收口本类。
 */
class PipController(private val activity: Activity) {

    /** 是否支持 PiP：API 26+ 且系统带画中画特性 */
    fun supportsPip(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
        val pm = activity.packageManager
        return pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    /** 播放中/暂停态变化时更新 autoEnterEnabled；小窗模式下直接跳过（互斥） */
    fun update(playing: Boolean, floatMode: Boolean) {
        if (!supportsPip()) return
        if (floatMode) return
        val params = android.app.PictureInPictureParams.Builder()
            .setAutoEnterEnabled(playing)
            .build()
        applyParams(params)
    }

    /** setPictureInPictureParams 需 API 26+（supportsPip 已含版本判断） */
    private fun applyParams(params: android.app.PictureInPictureParams) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            activity.setPictureInPictureParams(params)
        }
    }
}
