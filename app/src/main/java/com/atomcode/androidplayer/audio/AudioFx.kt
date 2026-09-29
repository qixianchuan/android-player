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
     * 静默丢弃旧引擎并重建一次；仍失败返回 null 供调用方降级。
     */
    fun safeEngine(context: Context): Equalizer? {
        val cached = engine(context) ?: return null
        return try {
            cached.numberOfBands // 轻量自检（内部 checkStatus，死引擎在此抛）
            cached
        } catch (_: RuntimeException) {
            dropEngine(cached)
            engine(context)
        }
    }

    /** 丢弃已死的缓存引擎（只清"确实是我们手里这一个"，避免误清别人重建好的）。 */
    private fun dropEngine(dead: Equalizer) {
        synchronized(this) {
            if (engine !== dead) return
            runCatching { dead.release() }
            engine = null
        }
    }

    /**
     * R63 F-3：**所有** Equalizer native 调用的唯一入口，调用方不再直接碰引擎。
     *
     * 为什么要这一层：R62 的 [safeEngine] 自检只覆盖 `numberOfBands` 一次，而自检通过
     * **不代表后续调用安全**——引擎仍可能在自检之后死掉（AudioFlinger 重启、音频路由切换、
     * PlaybackService 释放导致 audioSessionId 失效）。javap 实测 android-36：
     * `getBandLevel` / `getBandLevelRange` / `getCenterFreq` / `getNumberOfBands` / `setBandLevel`
     * 的 throws 子句完全相同（IllegalArgumentException/IllegalStateException/UnsupportedOperationException），
     * `AudioEffect.getEnabled` / `setEnabled` 抛 IllegalStateException——
     * 即**每一个入口都可能抛**，R62 之后 PlayerDialogs 里仍有 6 处裸调用（其中 1 处在
     * 打开面板的第一个循环体内，是"打开面板第一秒就崩"的最短路径）。
     *
     * 失败语义与 [safeEngine] 一致：丢弃死引擎并用新引擎重试**一次**（getter/setter 都幂等，
     * 重试安全）；仍失败返回 null，由调用方降级（静默忽略或提示"不支持"）。
     */
    fun <T> safeCall(context: Context, block: (Equalizer) -> T): T? {
        val first = safeEngine(context) ?: return null
        return try {
            block(first)
        } catch (_: RuntimeException) {
            dropEngine(first)
            val fresh = engine(context) ?: return null
            try {
                block(fresh)
            } catch (_: RuntimeException) {
                dropEngine(fresh)
                null
            }
        }
    }
}
