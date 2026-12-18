package com.atomcode.androidplayer.util

import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * R74：媒体标题解析（播放历史 / 收藏 / 队列共用）。
 *
 * 背景（R73 冒烟实测缺陷）：历史列表标题此前直接取 `mediaId.substringAfterLast('/')`，
 * 而本地视频的 mediaId 是 `content://media/external/video/media/1000000058`——末段是
 * MediaStore 数字 id，历史列表于是显示 `1000000058（断点 0:07）` 而不是文件名。
 *
 * 解析优先级：
 * 1. 调用方显式传入的标题（本地库分组时已拿到 `DISPLAY_NAME`，不走额外查询）；
 * 2. `content://` 媒体 URI：按该 URI 查询 `MediaStore.MediaColumns.DISPLAY_NAME`（失败/空则忽略）；
 * 3. 回退：取 URI 末段（去掉 `?query` / `#fragment`，保留原有无末段时回退整串的语义）。
 */
object MediaTitleResolver {

    /** 纯字符串回退：网络 URL 取文件名段，content URI 取末段（通常即数字 id，仅作兜底） */
    fun fallbackTitle(mediaId: String): String =
        mediaId.substringBefore('#').substringBefore('?').substringAfterLast('/').ifBlank { mediaId }

    /** 只有 content:// 才值得查 MediaStore 显示名（http/https/本地文件路径没有可查项） */
    fun shouldLookupDisplayName(mediaId: String): Boolean =
        mediaId.startsWith("content://", ignoreCase = true)

    /** R74 存量数据修复：旧记录把 MediaStore 数字 id 当标题存了；用于显示层按 mediaId 重新解析 */
    fun looksLikeNumericId(text: String): Boolean =
        text.isNotBlank() && text.all { it.isDigit() }

    /**
     * 面向调用方的解析入口：preferredTitle 优先；本地 content URI 查显示名；最后回退末段。
     * 查询/权限异常一律吞掉回退（历史标题失败不该影响播放）。
     */
    fun resolve(context: Context?, mediaId: String, preferredTitle: String? = null): String =
        resolveWith(
            mediaId = mediaId,
            preferredTitle = preferredTitle,
            lookup = if (context != null && shouldLookupDisplayName(mediaId)) {
                { lookupDisplayName(context, mediaId) }
            } else {
                null
            },
        )

    /** 可单测的核心决策（不依赖 Android Context）：注入 lookup 便于断言优先级与异常回退 */
    internal fun resolveWith(
        mediaId: String,
        preferredTitle: String?,
        lookup: (() -> String?)?,
    ): String {
        val preferred = preferredTitle?.trim()
        if (!preferred.isNullOrEmpty()) return preferred
        if (shouldLookupDisplayName(mediaId) && lookup != null) {
            val resolved = runCatching { lookup() }.getOrNull()?.trim()
            if (!resolved.isNullOrEmpty()) return resolved
        }
        return fallbackTitle(mediaId)
    }

    private fun lookupDisplayName(context: Context, mediaId: String): String? =
        context.contentResolver.query(
            Uri.parse(mediaId),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
}