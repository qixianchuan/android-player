package com.atomcode.androidplayer

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.atomcode.androidplayer.databinding.ActivityMainBinding
import com.atomcode.androidplayer.kernel.KernelError
import com.atomcode.androidplayer.kernel.KernelListener
import com.atomcode.androidplayer.kernel.KernelMediaSource
import com.atomcode.androidplayer.kernel.KernelPlayer
import com.atomcode.androidplayer.kernel.KernelState
import com.atomcode.androidplayer.kernel.Media3Kernel

/**
 * V0.3：MainActivity 改用 KernelPlayer 抽象（不直接依赖 ExoPlayer）。
 * - 内核创建走 Media3Kernel（将来按 06 草案换 IjkKernel 只改这一行工厂）
 * - 内核事件经 KernelListener 转发控制器
 * - 生命周期：onStop 释放（API 24+ 策略，docs/learning/02 §4）
 */
class MainActivity : AppCompatActivity(), PlayerControllerView.Host {

    private lateinit var binding: ActivityMainBinding

    private var kernel: KernelPlayer? = null

    private val kernelListener = object : KernelListener {
        override fun onStateChanged(state: KernelState) {
            binding.controllerView.onKernelStateChanged(state)
        }

        override fun onProgressChanged(positionMs: Long, bufferedPercentage: Int) {
            binding.controllerView.onKernelProgress(positionMs, bufferedPercentage)
        }

        override fun onError(error: KernelError) {
            // V0.3 先做最小提示；分类重试策略在 V0.4 完善
            android.widget.Toast.makeText(
                this@MainActivity,
                getString(R.string.play_error, error.category.name, error.message ?: ""),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnPlayMp4.setOnClickListener { playUrl(SAMPLE_MP4) }
        binding.btnPlayHls.setOnClickListener { playUrl(SAMPLE_HLS, MIME_HLS) }
        binding.btnPlayDash.setOnClickListener { playUrl(SAMPLE_DASH, MIME_DASH) }

        binding.controllerView.bind(this)

        setupLocalVideos()
    }

    // Host 接口：控制器只读的内核引用
    override val kernelRef: KernelPlayer?
        get() = kernel

    override fun onToggleFullscreen() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun playUrl(url: String, mimeType: String? = null) {
        releaseKernel()
        val k = Media3Kernel(this)
        k.setListener(kernelListener)
        kernel = k
        k.prepare(KernelMediaSource(uri = url, mimeType = mimeType))
        k.play()
    }

    // ---------- 本地视频库（V0.3：MediaStore 扫描，需要读权限） ----------

    private fun setupLocalVideos() {
        binding.btnRefreshLocal.setOnClickListener {
            if (!hasReadPermission()) {
                requestReadPermission()
            } else {
                loadLocalVideos()
            }
        }
        binding.localList.layoutManager = LinearLayoutManager(this)
        binding.localList.adapter = VideoAdapter { source -> playUrl(source) }
    }

    private fun hasReadPermission(): Boolean =
        checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestReadPermission() {
        requestPermissions(arrayOf(android.Manifest.permission.READ_MEDIA_VIDEO), REQ_PERMISSION)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSION && grantResults.firstOrNull() ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            loadLocalVideos()
        }
    }

    private fun loadLocalVideos() {
        val list = mutableListOf<LocalVideo>()
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            android.provider.MediaStore.Video.Media._ID,
            android.provider.MediaStore.Video.Media.DISPLAY_NAME,
            android.provider.MediaStore.Video.Media.DURATION,
        )
        contentResolver.query(collection, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val contentUri = android.content.ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                list.add(LocalVideo(contentUri.toString(), cursor.getString(nameCol) ?: ""))
            }
        }
        (binding.localList.adapter as? VideoAdapter)?.submit(list)
    }

    data class LocalVideo(val uri: String, val name: String)

    private class VideoAdapter(
        private val onClick: (String) -> Unit,
    ) : RecyclerView.Adapter<VideoAdapter.VH>() {

        private val items = mutableListOf<LocalVideo>()

        fun submit(list: List<LocalVideo>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(
                LayoutInflater.from(parent.context)
                    .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
            )

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.text.text = item.name
            holder.text.setPadding(32, 24, 32, 24)
            holder.text.setOnClickListener { onClick(item.uri) }
        }

        override fun getItemCount(): Int = items.size
    }

    override fun onDestroy() {
        super.onDestroy()
        // 解除控制器绑定，避免持有 View 泄漏
        binding.controllerView.unbind()
    }

    override fun onStop() {
        super.onStop()
        releaseKernel() // 视频类 App：进后台即释放（后台续播是 V0.4 MediaSession 的事）
    }

    private fun releaseKernel() {
        kernel?.release()
        kernel = null
    }

    companion object {
        // docs/learning/05 §A 公开测试流
        private const val SAMPLE_MP4 =
            "https://storage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
        private const val SAMPLE_HLS = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
        private const val SAMPLE_DASH =
            "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd"

        private const val MIME_HLS = "application/x-mpegURL"
        private const val MIME_DASH = "application/dash+xml"

        private const val REQ_PERMISSION = 1001
    }
}
