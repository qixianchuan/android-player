package com.atomcode.androidplayer

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer

/**
 * 播放器实例工厂：统一 Builder 配置（音频焦点、快进快退步长）
 * 06 草案将来会把它演化成 Media3Kernel，V0.1 先保持最简
 */
object ExoPlayerFactory {

    fun create(context: Context): ExoPlayer =
        ExoPlayer.Builder(context)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .build()
}
