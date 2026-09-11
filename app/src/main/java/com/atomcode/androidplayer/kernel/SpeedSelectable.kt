package com.atomcode.androidplayer.kernel

/**
 * 可选扩展接口：倍速查询与档位（06 草案 §四 "能力扩展：差异不进核心接口"）。
 *
 * setSpeed 已在核心接口 KernelPlayer（两家内核都有），本接口只补充
 * Media3/ijk 签名差异之外的部分：当前速度查询（ijk 无查询 API，实现方自行记忆）
 * 与 UI 档位。核心层 `kernel is SpeedSelectable` 探测能力。
 */
interface SpeedSelectable {

    /** 常用倍速档位（0.5x ~ 3.0x），UI 直接引用 */
    val speedPresets: List<Float>
        get() = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

    /** 当前倍速（未设置过返回 1.0f） */
    fun currentSpeed(): Float
}
