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

    /** Equalizer 引擎（不支持返回 null）。R62：失败分类处理——
     *  只把"能力型异常"（UnsupportedOperationException/IllegalArgumentException，真不支持）
     *  固化到 engineFailed；占用冲突/AudioFlinger 重启等瞬时可恢复失败只本次返回 null，
     *  保留下次重试——旧实现 catch-all 把一次偶发失败永久固化成"设备不支持"。 */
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
            } catch (_: UnsupportedOperationException) {
                engineFailed = true
                null
            } catch (_: IllegalArgumentException) {
                // 能力型参数拒绝（如 session 不支持音效）：固化
                engineFailed = true
                null
            } catch (_: RuntimeException) {
                // 放在两个能力型 catch 之后（它们都是 RuntimeException 子类，顺序即分型）；
                // ERROR_DEAD_OBJECT / NO_MEMORY 等瞬时失败：不固化，下次重建
                engine = null
                null
            }
        }
    }

    /**
     * R62：UI 侧安全入口——缓存的引擎可能已被 native 端死亡（checkStatus 在
     * numberOfBands/bandLevelRange 查询时抛 RuntimeException 崩主线程）。自检失败时
     * 静默丢弃旧引擎并重建一次；仍失败返回 null 供调用方降级提示。
     */
    fun safeEngine(context: Context): Equalizer? {
        val cached = engine(context) ?: return null
        return try {
            cached.numberOfBands // 轻量自检（内部 checkStatus，死引擎在此抛）
            cached
        } catch (_: RuntimeException) {
            synchronized(this) {
                runCatching { cached.release() }
                engine = null
            }
            engine(context)
        }
    }
}
