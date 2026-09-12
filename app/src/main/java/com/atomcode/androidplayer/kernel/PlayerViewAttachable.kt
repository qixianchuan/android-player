package com.atomcode.androidplayer.kernel

/**
 * 可选扩展接口：把内核渲染挂到 Media3 的 PlayerView（R38 自 MainActivity 三处
 * `when (k) { Media3ControllerKernel -> attachPlayerView; IjkPlayerKernel -> attachPlayerView }`
 * 同款分叉中统一出来）。
 *
 * 之前两内核各自定义了 attachPlayerView（签名还不一致：Media3 可空 / ijk 非空），
 * UI 层只能靠 `when` 类型分叉逐个处理。按 06 草案 §四"差异能力走可选扩展"，
 * 这里统一成同一个可空签名，UI 层 `k as? PlayerViewAttachable` 探测后直接调用。
 */
interface PlayerViewAttachable {

    /** 挂 PlayerView（null = 解绑，如悬浮窗移除时清空） */
    fun attachPlayerView(view: androidx.media3.ui.PlayerView?)
}
