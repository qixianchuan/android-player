package com.atomcode.androidplayer.audio

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.Equalizer

/**
 * 音效引擎单例（R19，服务 V0.7 均衡器）：
 * - audioSessionId 应用级固定分配（AudioManager.generateAudioSessionId），
 *   PlaybackService 创建 ExoPlayer 时挂上，Equalizer 引擎与播放器共享同一 session
 * - 引擎懒创建：设备/ROM 不支持（UnsupportedOperationException 等）记失败标志，UI 侧降级
 * - **能力边界**：EQ 只对走该 session 的输出生效——Media3 内核 ✅；ijk（自有 session）
 *   与 Cast（远端渲染）不生效，UI 按 kernelRef 类型探测
 */
object AudioFx {

    @Volatile
    private var sessionId: Int? = null

    @Volatile
    private var engine: Equalizer? = null

    @Volatile
    private var engineFailed = false

    fun sessionId(context: Context): Int {
        sessionId?.let { return it }
        synchronized(this) {
            sessionId?.let { return it }
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val id = am.generateAudioSessionId()
            sessionId = id
            return id
        }
    }

    /** Equalizer 引擎（不支持返回 null，结果缓存避免反复尝试） */
    fun engine(context: Context): Equalizer? {
        engine?.let { return it }
        if (engineFailed) return null
        synchronized(this) {
            engine?.let { return it }
            return try {
                // R57：优先级传 15（UI 控制应取最高，官方约定 0=最低）——传 0 时其他
                // 占用同 session 的音效引擎可能抢占本引擎的控制权
                Equalizer(15, sessionId(context)).also {
                    engine = it
                }
            } catch (_: Exception) {
                engineFailed = true
                null
            }
        }
    }
}
