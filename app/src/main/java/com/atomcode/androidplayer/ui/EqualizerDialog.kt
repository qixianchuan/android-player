package com.atomcode.androidplayer.ui

import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.audio.AudioFx

/**
 * 均衡器面板（R19：Equalizer 挂应用级 audioSessionId，逐频段 SeekBar；R74 自 PlayerDialogs 拆出）。
 * R63 F-3：全部 native 调用收口到 AudioFx.safeCall（任意一步失败即整体放弃并提示）。
 */
internal class EqualizerDialog(private val activity: AppCompatActivity) {

    fun show() {
        val range = AudioFx.safeCall(activity) { it.bandLevelRange } // [min, max] milliBel，通常 -1500~1500
        val numBands = AudioFx.safeCall(activity) { it.numberOfBands.toInt() }
        if (range == null || numBands == null) {
            activity.toast(R.string.eq_unsupported)
            return
        }
        val num = numBands

        // 逐频段快照：任一频段读失败即整体放弃（引擎已死，后面再建 UI 也是错的）
        data class Band(val index: Short, val freqMilliHz: Int, val levelMilliBel: Short)
        val bands = ArrayList<Band>(num)
        for (i in 0 until num) {
            val idx = i.toShort()
            val freq = AudioFx.safeCall(activity) { it.getCenterFreq(idx) } ?: run {
                activity.toast(R.string.eq_unsupported); return
            }
            val level = AudioFx.safeCall(activity) { it.getBandLevel(idx) } ?: run {
                activity.toast(R.string.eq_unsupported); return
            }
            bands.add(Band(idx, freq.toInt(), level))
        }

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val enableSwitch = Switch(activity).apply {
            text = activity.getString(R.string.eq_enable)
            isChecked = AudioFx.safeCall(activity) { it.enabled } ?: false
            setOnCheckedChangeListener { _, checked ->
                // 失败静默忽略：引擎已死，用户无从处置，不该因此崩主线程
                AudioFx.safeCall(activity) { eq -> eq.enabled = checked }
            }
        }
        container.addView(enableSwitch)

        for (band in bands) {
            val freqLabel = PlayerDialogLogic.formatFrequency(band.freqMilliHz)
            val levelLabel = TextView(activity).apply {
                textSize = 12f
                text = "$freqLabel  ${PlayerDialogLogic.formatBandLevel(band.levelMilliBel.toInt())}"
            }
            val seek = SeekBar(activity).apply {
                max = range[1].toInt() - range[0].toInt()
                progress = (band.levelMilliBel.toInt() - range[0].toInt()).coerceIn(0, max)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val level = (progress + range[0]).toShort()
                        AudioFx.safeCall(activity) { eq -> eq.setBandLevel(band.index, level) }
                        levelLabel.text = "$freqLabel  ${PlayerDialogLogic.formatBandLevel(level.toInt())}"
                    }

                    override fun onStartTrackingTouch(sb: SeekBar) {}

                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            }
            container.addView(levelLabel)
            container.addView(seek)
        }

        AlertDialog.Builder(activity)
            .setTitle(R.string.tools_equalizer)
            .setView(container)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}