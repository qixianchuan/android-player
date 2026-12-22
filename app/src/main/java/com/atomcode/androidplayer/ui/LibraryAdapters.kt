package com.atomcode.androidplayer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.atomcode.androidplayer.R
import com.atomcode.androidplayer.data.LibraryRepository
import com.atomcode.androidplayer.playback.PlaybackPositionStore

/**
 * 本地媒体库与播放历史的列表 Adapter（R45 自 MainActivity 抽出，V1.3 架构健康"拆解五"）。
 *
 * 原来它们是 MainActivity 的嵌套私有类，跟着 Activity 一起膨胀；抽出后只依赖
 * 数据模型与 onClick 回调，可独立复用。
 */

class HistoryAdapter(
    private val onClick: (String) -> Unit,
) : RecyclerView.Adapter<HistoryAdapter.VH>() {

    private val items = mutableListOf<PlaybackPositionStore.HistoryEntry>()

    fun submit(list: List<PlaybackPositionStore.HistoryEntry>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class VH(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(
            LayoutInflater.from(parent.context)
                .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
        ).also { vh ->
            // TV 焦点适配：列表行获得遥控器焦点时高亮
            vh.text.setBackgroundResource(R.drawable.list_row_focus)
        }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        val text = holder.text
        if (e.mediaId.isBlank()) {
            // 空态占位行
            text.text = e.title
            text.isEnabled = false
            text.isFocusable = false
            text.setOnClickListener(null)
            text.setPadding(32, 24, 32, 24)
            return
        }
        val posSec = e.positionMs / 1000
        text.text = text.context.getString(
            R.string.history_item_format,
            e.title,
            posSec / 60,
            posSec % 60,
        )
        text.setPadding(32, 16, 32, 16)
        text.isEnabled = true
        // R76：TV / 键盘可达性——可点击行必须可获焦，list_row_focus 高亮才会生效
        text.isFocusable = true
        text.setOnClickListener { onClick(e.mediaId) }
    }

    override fun getItemCount(): Int = items.size
}

sealed class Row {
    data class Folder(val name: String) : Row()
    data class Video(val item: LibraryRepository.LocalVideo) : Row()
}

class VideoAdapter(
    private val onClick: (LibraryRepository.LocalVideo) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val rows = mutableListOf<Row>()

    fun submit(grouped: List<Pair<String, List<LibraryRepository.LocalVideo>>>) {
        rows.clear()
        grouped.forEach { (folder, videos) ->
            if (videos.isNotEmpty()) {
                rows.add(Row.Folder(folder))
                videos.forEach { rows.add(Row.Video(it)) }
            }
        }
        notifyDataSetChanged()
    }

    class VH(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun getItemViewType(position: Int): Int =
        if (rows[position] is Row.Folder) TYPE_FOLDER else TYPE_VIDEO

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(
            LayoutInflater.from(parent.context)
                .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
        ).also { vh ->
            // TV 焦点适配：列表行获得遥控器焦点时高亮
            vh.text.setBackgroundResource(R.drawable.list_row_focus)
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val text = (holder as VH).text
        when (val row = rows[position]) {
            is Row.Folder -> {
                text.text = text.context.getString(R.string.local_folder_label, row.name)
                text.setPadding(32, 24, 32, 12)
                text.isEnabled = false
                text.isFocusable = false
                text.setOnClickListener(null)
            }
            is Row.Video -> {
                val v = row.item
                val meta = formatMeta(v)
                text.text = if (meta.isEmpty()) {
                    v.name
                } else {
                    text.context.getString(R.string.local_video_row, v.name, meta)
                }
                text.setPadding(64, 16, 32, 16)
                text.isEnabled = true
                text.isFocusable = true
                text.setOnClickListener { onClick(v) }
            }
        }
    }

    private fun formatMeta(v: LibraryRepository.LocalVideo): String {
        val parts = mutableListOf<String>()
        if (v.durationMs > 0) {
            val totalSec = v.durationMs / 1000
            parts.add("%02d:%02d".format(totalSec / 60, totalSec % 60))
        }
        if (v.sizeBytes > 0) {
            val mb = v.sizeBytes / (1024.0 * 1024.0)
            parts.add(if (mb >= 1024) "%.2fGB".format(mb / 1024) else "%.1fMB".format(mb))
        }
        return parts.joinToString(" · ")
    }

    override fun getItemCount(): Int = rows.size

    private companion object {
        const val TYPE_FOLDER = 0
        const val TYPE_VIDEO = 1
    }
}
