package com.atomcode.androidplayer

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.atomcode.androidplayer.databinding.ActivityMainBinding

/**
 * V0.2：弃用 PlayerView 默认控制栏，接入自定义 PlayerControllerView。
 * - use_controller=false，PlayerView 只做渲染层（docs/learning/02 §2.3）
 * - 控制器手势/进度/全屏（docs/learning/03 R6 小结）
 * - 生命周期：onStop 释放（API 24+ 策略，docs/learning/02 §4）
 */
class MainActivity : AppCompatActivity(), PlayerControllerView.Host {

    private lateinit var binding: ActivityMainBinding

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // R3 结论：判断"真正在播"用 isPlaying，不要拼 state 条件
            binding.controllerView.onPlayerStateChanged()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnPlayMp4.setOnClickListener { playUrl(SAMPLE_MP4) }
        binding.btnPlayHls.setOnClickListener { playUrl(SAMPLE_HLS) }
        binding.btnPlayDash.setOnClickListener { playUrl(SAMPLE_DASH) }

        binding.controllerView.bind(this)
    }

    // Host 接口：控制器只读的播放器引用
    override val player: ExoPlayer?
        get() = currentPlayer

    private var currentPlayer: ExoPlayer? = null

    override fun onToggleFullscreen() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun playUrl(url: String) {
        releasePlayer()
        val newPlayer = ExoPlayerFactory.create(this)
        newPlayer.addListener(playerListener)
        currentPlayer = newPlayer
        binding.playerView.player = newPlayer
        newPlayer.setMediaItem(MediaItem.fromUri(url))
        newPlayer.prepare()
        newPlayer.play()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 解除控制器绑定，停止进度轮询 Handler，避免持有 View 泄漏
        binding.controllerView.unbind()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer() // 视频类 App：进后台即释放（后台续播是 V0.4 MediaSession 的事）
    }

    private fun releasePlayer() {
        currentPlayer?.removeListener(playerListener)
        currentPlayer?.release()
        currentPlayer = null
        binding.playerView.player = null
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
