package com.atomcode.androidplayer

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.atomcode.androidplayer.databinding.ActivityMainBinding

/**
 * V0.1 最小可播：官方五步法（docs/learning/02 §2 与 R2 小结）
 * 依赖 → 创建实例 → 绑定视图 → prepare+MediaItem → release
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnPlayMp4.setOnClickListener { playUrl(SAMPLE_MP4) }
        binding.btnPlayHls.setOnClickListener { playUrl(SAMPLE_HLS) }
        binding.btnPlayDash.setOnClickListener { playUrl(SAMPLE_DASH) }
    }

    private fun playUrl(url: String) {
        releasePlayer()
        player = ExoPlayerFactory.create(this)
        binding.playerView.player = player
        player?.apply {
            setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
            prepare()
            play()
        }
    }

    private var player: androidx.media3.exoplayer.ExoPlayer? = null

    // API 24+：onStart 创建 / onStop 释放（docs/learning/02 §4）
    override fun onStart() {
        super.onStart()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
        binding.playerView.player = null
    }

    private fun releasePlayer() {
        player?.release()
        player = null
    }

    companion object {
        // docs/learning/05 §A 公开测试流
        private const val SAMPLE_MP4 =
            "https://storage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
        private const val SAMPLE_HLS = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
        private const val SAMPLE_DASH =
            "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd"
    }
}
