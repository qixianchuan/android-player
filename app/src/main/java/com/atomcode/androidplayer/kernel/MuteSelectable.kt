package com.atomcode.androidplayer.kernel

/**
 * 可选扩展接口：设备静音（R32c，media3 1.9+ 红利 Player.mute()/unmute()）。
 *
 * Media3 一等支持（isDeviceMuted/mute/unmute）；ijk 无设备静音 API（只有流音量），
 * 故按 06 草案 §四"差异不进核心接口"走扩展，UI 用 `kernel is MuteSelectable` 探测后展示。
 */
interface MuteSelectable {

    /** 当前是否处于静音态 */
    fun isMuted(): Boolean

    /** 切换静音（true=静音） */
    fun setMuted(muted: Boolean)
}
