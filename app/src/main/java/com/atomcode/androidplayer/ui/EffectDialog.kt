package com.atomcode.androidplayer.ui

import android.widget.Button
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.atomcode.androidplayer.R

/**
 * 滤镜参数面板（R74 自 PlayerDialogs 拆出；R12/V0.5 行为不变）：
 * 亮度/对比度/饱和度/色温滑杆 + 镜像 + 复位缩放平移 + 关闭滤镜。
 */
internal class EffectDialog(
    private val activity: AppCompatActivity,
    private val host: PlayerDialogs.Host,
) {

    fun show() {
        val panel = activity.layoutInflater.inflate(R.layout.view_effect_panel, null)
        val seek = panel.findViewById<SeekBar>(R.id.effectBrightnessSeek)
        val contrastSeek = panel.findViewById<SeekBar>(R.id.effectContrastSeek)
        val saturationSeek = panel.findViewById<SeekBar>(R.id.effectSaturationSeek)
        val temperatureSeek = panel.findViewById<SeekBar>(R.id.effectTemperatureSeek)
        val btnMirror = panel.findViewById<Button>(R.id.btnMirror)
        val btnReset = panel.findViewById<Button>(R.id.btnResetTransform)
        val btnDisable = panel.findViewById<Button>(R.id.btnDisableEffect)

        // 初值回显（0~100/200 刻度 ↔ 各自取值域换算）
        seek.progress = EffectScale.brightnessProgress(host.effectView.currentBrightness())
        contrastSeek.progress = EffectScale.contrastProgress(host.effectView.currentContrast())
        saturationSeek.progress = EffectScale.saturationProgress(host.effectView.currentSaturation())
        temperatureSeek.progress = EffectScale.temperatureProgress(host.effectView.currentTemperature())
        btnMirror.setText(
            if (host.effectView.isMirror()) R.string.effect_mirror_on else R.string.effect_mirror_off
        )

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setBrightness(EffectScale.brightnessValue(progress))
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        contrastSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setContrast(EffectScale.contrastValue(progress))
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        saturationSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setSaturation(EffectScale.saturationValue(progress))
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        temperatureSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.effectView.setTemperature(EffectScale.temperatureValue(progress))
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}

            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        btnMirror.setOnClickListener {
            val next = !host.effectView.isMirror()
            host.effectView.setMirror(next)
            btnMirror.setText(if (next) R.string.effect_mirror_on else R.string.effect_mirror_off)
        }
        btnReset.setOnClickListener { host.effectView.resetTransform() }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.ctrl_effect)
            .setView(panel)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        btnDisable.setOnClickListener {
            host.disableEffect()
            dialog.dismiss()
        }
    }
}