package com.atomcode.androidplayer

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * R64 新增：构造期 base-context 误用回归网。
 *
 * 背景（R64 P0）：orientationLocked 曾在属性初始化器里读 SharedPreferences——属性初始化器
 * 在构造期执行，而 Activity 实例化时 attachBaseContext 未执行，base context 为 null，
 * MainActivity 启动即 NPE（2026-09-11 V0.2 收尾入库，编译/单测/走查均覆盖不到构造期，
 * 直到 R64 首次上模拟器才暴露，R36 真机冒烟自此一直推迟）。
 *
 * 只跑构造器（含属性初始化器）：其中任何 base-context 误用
 * （getSharedPreferences / getSystemService / resources 等）都会在此 NPE 转红。
 * Robolectric 只为提供 main looper（androidx.lifecycle 在 ComponentActivity 构造期就要查它）。
 *
 * 刻意不做 Robolectric.buildActivity 全生命周期：AppCompat 1.7 的主题初始化在
 * Robolectric 资源管线下会因 abc_vector_test 抛 NotFoundException（APK 侧 aapt2 dump
 * 证实资源在表里，属测试环境资源合并问题，与本缺陷无关），全流程网待环境问题解决后再补。
 */
@RunWith(RobolectricTestRunner::class)
class MainActivityLaunchTest {

    @Test
    fun `activity constructs without touching base context`() {
        // 与系统 instantiateActivity 同一入口：只跑构造器（含属性初始化器）。
        // R64 修复前：prefs lazy 在此处被 orientationLocked 初始化器强制触发 → NPE。
        @Suppress("UNUSED_EXPRESSION")
        MainActivity()
    }
}
