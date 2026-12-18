package com.atomcode.androidplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * R74：PlayerDialogs 拆解时抽出的纯逻辑单测（no Android 依赖）。
 * 覆盖此前埋在弹窗里的边界：直播逐帧门卫、A-B 循环决策、时间/频率/增益/崩溃条目格式化、
 * 滤镜刻度换算与倍速档位匹配。
 */
class PlayerDialogLogicTest {

    // ---------- formatTimeMs ----------

    @Test
    fun `formatTimeMs formats minutes and seconds with zero padding`() {
        assertEquals("00:00", PlayerDialogLogic.formatTimeMs(0))
        assertEquals("00:05", PlayerDialogLogic.formatTimeMs(5_000))
        assertEquals("01:01", PlayerDialogLogic.formatTimeMs(61_000))
        assertEquals("59:59", PlayerDialogLogic.formatTimeMs(3_599_000))
    }

    @Test
    fun `formatTimeMs truncates sub-second remainder and clamps negative`() {
        assertEquals("00:01", PlayerDialogLogic.formatTimeMs(1_999))
        assertEquals("00:00", PlayerDialogLogic.formatTimeMs(-5_000))
    }

    // ---------- frameStepTarget ----------

    @Test
    fun `frameStepTarget moves by 40ms both directions`() {
        assertEquals(1_040L, PlayerDialogLogic.frameStepTarget(1_000, 10_000, 1))
        assertEquals(960L, PlayerDialogLogic.frameStepTarget(1_000, 10_000, -1))
    }

    @Test
    fun `frameStepTarget returns null for live stream duration not positive`() {
        assertNull(PlayerDialogLogic.frameStepTarget(1_000, 0, 1))
        assertNull(PlayerDialogLogic.frameStepTarget(1_000, -1, -1))
    }

    @Test
    fun `frameStepTarget clamps at start and at duration minus one`() {
        assertEquals(0L, PlayerDialogLogic.frameStepTarget(10, 10_000, -1))
        assertEquals(9_999L, PlayerDialogLogic.frameStepTarget(9_990, 10_000, 1))
    }

    @Test
    fun `frameStepTarget handles tiny duration safely`() {
        assertEquals(0L, PlayerDialogLogic.frameStepTarget(0, 1, 1))
        assertEquals(9L, PlayerDialogLogic.frameStepTarget(0, 10, 1))
    }

    // ---------- loopToggleAction ----------

    @Test
    fun `loopToggle disables when currently enabled`() {
        assertEquals(
            PlayerDialogLogic.LoopToggle.DISABLE,
            PlayerDialogLogic.loopToggleAction(enabled = true, a = 100, b = 200),
        )
        // 即使点位不全，开启态点击也是"关闭"（与原实现一致）
        assertEquals(
            PlayerDialogLogic.LoopToggle.DISABLE,
            PlayerDialogLogic.loopToggleAction(enabled = true, a = null, b = null),
        )
    }

    @Test
    fun `loopToggle needs both points and a before b`() {
        assertEquals(
            PlayerDialogLogic.LoopToggle.NEED_AB,
            PlayerDialogLogic.loopToggleAction(false, null, 200),
        )
        assertEquals(
            PlayerDialogLogic.LoopToggle.NEED_AB,
            PlayerDialogLogic.loopToggleAction(false, 100, null),
        )
        assertEquals(
            PlayerDialogLogic.LoopToggle.NEED_AB,
            PlayerDialogLogic.loopToggleAction(false, 200, 100),
        )
        assertEquals(
            PlayerDialogLogic.LoopToggle.NEED_AB,
            PlayerDialogLogic.loopToggleAction(false, 100, 100),
        )
    }

    @Test
    fun `loopToggle enables when a is strictly before b`() {
        assertEquals(
            PlayerDialogLogic.LoopToggle.ENABLE,
            PlayerDialogLogic.loopToggleAction(false, 100, 200),
        )
    }

    // ---------- screenshotFileName / speed ----------

    @Test
    fun `screenshot file name embeds timestamp and jpg extension`() {
        assertEquals("androidplayer_1234567890.jpg", PlayerDialogLogic.screenshotFileName(1_234_567_890L))
    }

    @Test
    fun `speed label and checked index match presets`() {
        assertEquals("1.5x", PlayerDialogLogic.speedLabel(1.5f))
        val presets = listOf(0.5f, 1.0f, 1.5f, 2.0f)
        assertEquals(2, PlayerDialogLogic.speedCheckedIndex(presets, 1.5f))
        assertEquals(-1, PlayerDialogLogic.speedCheckedIndex(presets, 1.25f))
    }

    // ---------- equalizer formatting ----------

    @Test
    fun `formatFrequency uses kHz at one million milliHz and otherwise Hz`() {
        assertEquals("20kHz", PlayerDialogLogic.formatFrequency(20_000_000))
        assertEquals("1kHz", PlayerDialogLogic.formatFrequency(1_000_000))
        assertEquals("999Hz", PlayerDialogLogic.formatFrequency(999_999))
        assertEquals("250Hz", PlayerDialogLogic.formatFrequency(250_000))
    }

    @Test
    fun `formatBandLevel divides milliBel by one hundred`() {
        assertEquals("-15dB", PlayerDialogLogic.formatBandLevel(-1_500))
        assertEquals("0dB", PlayerDialogLogic.formatBandLevel(0))
        assertEquals("3dB", PlayerDialogLogic.formatBandLevel(300))
    }

    // ---------- crashLogLabel ----------

    @Test
    fun `crash log label parses timestamp and formats size in KB`() {
        val label = PlayerDialogLogic.crashLogLabel("crash_1700000000000.txt", 2_048L) { "12-15 10:30" }
        assertEquals("12-15 10:30 · 2KB", label)
    }

    @Test
    fun `crash log label falls back to raw name for non numeric timestamp`() {
        val label = PlayerDialogLogic.crashLogLabel("crash_manual.txt", 1_023L) { "unused" }
        assertEquals("crash_manual.txt · 0KB", label)
    }

    // ---------- EffectScale ----------

    @Test
    fun `effect scale maps current values to initial seek progress`() {
        assertEquals(50, EffectScale.brightnessProgress(0.5f))
        assertEquals(50, EffectScale.contrastProgress(1.0f))
        assertEquals(100, EffectScale.saturationProgress(1.0f))
        assertEquals(50, EffectScale.temperatureProgress(0.0f))
    }

    @Test
    fun `effect scale maps seek progress back to effect values`() {
        assertEquals(0.35f, EffectScale.brightnessValue(35), 0.0001f)
        assertEquals(0.85f, EffectScale.contrastValue(35), 0.0001f)
        assertEquals(0.35f, EffectScale.saturationValue(35), 0.0001f)
        assertEquals(-0.15f, EffectScale.temperatureValue(35), 0.0001f)
    }
}