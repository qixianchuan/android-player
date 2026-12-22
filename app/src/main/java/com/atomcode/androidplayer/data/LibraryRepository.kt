package com.atomcode.androidplayer.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.atomcode.androidplayer.R

/**
 * 媒体库数据层（R34 自 MainActivity 抽出，V1.3 架构健康第一步）：
 * - 模型 LocalVideo / SortMode
 * - MediaStore 扫描（搜索过滤走 SQL LIKE，内存过滤取舍记 07 专题十）
 * - 分组排序纯逻辑（文件夹聚合 + 组内排序，可单测）
 */
object LibraryRepository {

    /** 本地视频条目（原 MainActivity.LocalVideo，字段不变） */
    data class LocalVideo(
        val uri: String,
        val name: String,
        val durationMs: Long = 0L,
        val sizeBytes: Long = 0L,
        val folder: String = "",
    )

    /** 排序模式（labelRes 留给 UI 层；数据层只关心比较键） */
    enum class SortMode { NAME, SIZE, DURATION }

    /**
     * 分组结果：文件夹名（字典序，**大小写无关**）→ 组内按排序模式排好的视频。
     *
     * R45：文件夹排序此前用 `compareBy { it }`，即 String 自然序——大小写敏感，
     * 与组内文件名排序（`lowercase()`）不一致。ROM/应用给出的 bucket 名大小写混用时
     * （"Camera" 与 "tiktok" 之类），用户会看到两段各自 alphabetical 的列表。
     */
        fun groupAndSort(
            videos: List<LocalVideo>,
            mode: SortMode,
        ): List<Pair<String, List<LocalVideo>>> =
            // R63 C-12：**分组与排序必须用同一个等价关系**。
            // 原实现是 `groupBy { it.folder }.toSortedMap(compareBy { it.lowercase() })`：
            //   · groupBy 用**原始字符串**做 key → `{"Camera": [...], "camera": [...]}`
            //   · toSortedMap 用 **lowercase** 的 comparator 构建 TreeMap
            // 两者不是同一个等价关系，于是 "Camera" 与 "camera" 比较结果为 0，
            // TreeMap.put 判定为同一个 key → **后写的覆盖先写的**，
            // 那个文件夹的视频从列表里**整组消失**且无任何提示。
            // 触发条件真实存在：SD 卡（FAT32/exFAT 默认不区分大小写，但 MediaStore 的
            // BUCKET_DISPLAY_NAME 保留原始大小写）上同时存在 `Camera/` 与 `camera/`
            // （例如从不同来源拷贝过）。
            //
            // 修法：先按 lowercase 归一化再分组，key 统一用 lowercase（显示仍可另取原名）。
            videos.groupBy { it.folder.lowercase() }
                .toSortedMap()
                .map { (folderKey, list) ->
                    val sorted = when (mode) {
                        SortMode.NAME -> list.sortedBy { it.name.lowercase() }
                        SortMode.SIZE -> list.sortedByDescending { it.sizeBytes }
                        SortMode.DURATION -> list.sortedByDescending { it.durationMs }
                    }
                    // 显示用**原始大小写**（取该组第一个出现的原名）。
                    // R63 首版直接返回 lowercase 的 key，被 LibraryRepositoryTest 三条用例抓出
                    // 期望 [Camera, Movies] 实得 [camera, movies]——那是把"修碰撞"做成了"改显示名"。
                    // 分组键要归一化（修碰撞），显示名要保真（不改用户看到的字），两件事分开。
                    list.first().folder to sorted
                }


    /** MediaStore 全量扫描（含 DISPLAY_NAME LIKE 搜索过滤） */
    fun loadLocalVideos(context: Context, query: String = ""): List<LocalVideo> {
        val list = mutableListOf<LocalVideo>()
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val selection =
            if (query.isEmpty()) null else "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?"
        val selectionArgs = if (query.isEmpty()) null else arrayOf("%$query%")
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME, // 所在文件夹名（分组用）
        )
        context.contentResolver.query(collection, projection, selection, selectionArgs, null)
            ?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val bucketCol =
                    cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val contentUri = ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                    list.add(
                        LocalVideo(
                            uri = contentUri.toString(),
                            name = cursor.getString(nameCol) ?: "",
                            durationMs = cursor.getLong(durCol),
                            sizeBytes = cursor.getLong(sizeCol),
                            folder = cursor.getString(bucketCol)
                                ?: context.getString(R.string.local_folder_other),
                        )
                    )
                }
            }
        return list
    }
}
