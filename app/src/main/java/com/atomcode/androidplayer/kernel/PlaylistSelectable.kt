package com.atomcode.androidplayer.kernel

/**
 * 可选扩展接口：播放列表（R11，服务 V0.6 连播）。
 *
 * 设计依据 06 草案 §四"差异不进核心"：Media3 有原生 timeline（无缝切换/AUTO transition），
 * ijk 无列表概念需内部队列模拟——实现方式差异大，故不进 KernelPlayer 核心接口，
 * 核心层 `kernel is PlaylistSelectable` 探测能力。
 *
 * 断点语义约定：仅起播项（startIndex）携带 startPositionMs（UI 层从 store 读出后填入），
 * 切换到其他项一律从头播——两内核行为保持一致；被切走的旧项进度由 UI 层负责落盘。
 */
interface PlaylistSelectable {

    /**
     * 建立播放队列并从 startIndex 起播。
     * 单项列表 = 普通播放（兼容旧行为）；重复调用以新列表整体替换。
     */
    fun setPlaylist(items: List<KernelMediaSource>, startIndex: Int = 0)

    /** 切到下一项（无队列或已是最后一项返回 false） */
    fun next(): Boolean

    /** 切到上一项（无队列或已是第一项返回 false） */
    fun previous(): Boolean

    /** 点选跳转到指定项（队列对话框用，SEEK 语义） */
    fun selectIndex(index: Int)

    /** 当前项下标（无队列时 -1） */
    val currentIndex: Int

    /** 队列长度（无队列时 0；单项播放为 1） */
    val itemCount: Int
}
