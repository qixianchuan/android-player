package com.atomcode.androidplayer.ui

import java.util.Locale

/**
 * R74：PlayerDialogs 拆解时抽出的纯逻辑（无 Android 依赖，纯 JUnit 可测）。
 *
 * 收口此前散落在各对话框里的判定/格式化：
 * - 时间显示、逐帧步进目标（含直播 duration<=0 门卫）、A-B 循环开关决策
 * - 截图文件名、均衡器频率/增益文案、倍速档位匹配、崩溃日志条目文案
 */
object PlayerDialogLogic {

    /** 逐帧按 25fps 近似（40ms/帧） */
    const val FRAME_STEP_MS = 40L

    /** A-B 循环按钮点击后的动作（与 PlaybackSession 的不变量一致） */
    enum class LoopToggle { DISABLE, NEED_AB, ENABLE }

    fun formatTimeMs(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    /**
     * 逐帧步进目标位置；durationMs<=0（直播）返回 null（调用方提示"直播不支持逐帧"）。
     * 上界钳到 durationMs-1（与原实现 `coerceIn(0, (duration-1).coerceAtLeast(0))` 一致）。
     */
    fun frameStepTarget(positionMs: Long, durationMs: Long, direction: Int): Long? {
        if (durationMs <= 0L) return null
        return (positionMs + FRAME_STEP_MS * direction)
            .coerceIn(0L, (durationMs - 1).coerceAtLeast(0L))
    }

    fun loopToggleAction(enabled: Boolean, a: Long?, b: Long?): LoopToggle = when {
        enabled -> LoopToggle.DISABLE
        a == null || b == null || a >= b -> LoopToggle.NEED_AB
        else -> LoopToggle.ENABLE
    }

    fun screenshotFileName(timestampMs: Long): String = "androidplayer_$timestampMs.jpg"

    fun formatFrequency(milliHz: Int): String =
        if (milliHz >= 1_000_000) "${milliHz / 1_000_000}kHz" else "${milliHz / 1000}Hz"

    fun formatBandLevel(milliBel: Int): String = "${milliBel / 100}dB"

    fun speedLabel(speed: Float): String = "${speed}x"

    fun speedCheckedIndex(presets: List<Float>, current: Float): Int =
        presets.indexOfFirst { it == current }

    /**
     * 崩溃日志条目文案：`crash_<时间戳>.txt` 解析为格式化时间，解析失败回退文件名；
     * 大小按 KB 向下取整（与原实现一致）。formatTs 注入便于测试固定时区/格式。
     */
    fun crashLogLabel(name: String, sizeBytes: Long, formatTs: (Long) -> String): String {
        val ts = name.removePrefix("crash_").removeSuffix(".txt").toLongOrNull()
        val whenText = ts?.let(formatTs) ?: name
        return "$whenText · ${sizeBytes / 1024}KB"
    }
}

/** 滤镜面板 SeekBar 刻度（0~100 / 0~200）与 EffectRenderView 取值域的双向换算 */
object EffectScale {
    fun brightnessProgress(brightness: Float): Int = (brightness * 100f).toInt()
    fun brightnessValue(progress: Int): Float = progress / 100f

    fun contrastProgress(contrast: Float): Int = ((contrast - 0.5f) / 1.0f * 100f).toInt()
    fun contrastValue(progress: Int): Float = 0.5f + progress / 100f

    fun saturationProgress(saturation: Float): Int = (saturation / 2f * 200f).toInt()
    fun saturationValue(progress: Int): Float = progress / 100f

    fun temperatureProgress(temperature: Float): Int = ((temperature + 0.5f) / 1.0f * 100f).toInt()
    fun temperatureValue(progress: Int): Float = progress / 100f - 0.5f
}