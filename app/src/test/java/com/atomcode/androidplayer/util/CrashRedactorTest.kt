package com.atomcode.androidplayer.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R50：崩溃日志脱敏纯逻辑单测（CrashRedactor）。
 *
 * 契约：只掩多用户编号与宿主用户名；包名/文件名/类名行号原样保留（可定位性优先）。
 */
class CrashRedactorTest {

    @Test
    fun `multi user id in app dir is masked but package and file kept`() {
        val out = CrashRedactor.redact("open(/data/user/0/com.atomcode.androidplayer/files/x.mp4)")
        assertEquals("open(/data/user/<id>/com.atomcode.androidplayer/files/x.mp4)", out)
    }

    @Test
    fun `secondary user id is masked too`() {
        assertEquals(
            "/data/user/<id>/com.other.app/databases/db",
            CrashRedactor.redact("/data/user/10/com.other.app/databases/db"),
        )
    }

    @Test
    fun `emulated storage user id is masked`() {
        assertEquals(
            "/storage/emulated/<id>/Movies/a.mp4",
            CrashRedactor.redact("/storage/emulated/0/Movies/a.mp4"),
        )
    }

    @Test
    fun `host user home name is masked`() {
        val out = CrashRedactor.redact("""at org.gradle.Worker.run(C:\Users\ASUS\WorkBuddy\tmp\a.kt:3)""")
        assertTrue(out.contains("""C:\Users\<user>\WorkBuddy\tmp\a.kt:3"""))
        assertFalse(out.contains("ASUS"))
    }

    @Test
    fun `legacy data data path without user id is untouched`() {
        // /data/data/<pkg>/ 等价 user 0，没有可掩的编号 → 原样保留
        val input = "/data/data/com.atomcode.androidplayer/cache/crash_1.txt"
        assertEquals(input, CrashRedactor.redact(input))
    }

    @Test
    fun `plain stack trace without device identifiers is untouched`() {
        val input = "java.lang.IllegalStateException: boom\n\tat com.atomcode.Foo.bar(Foo.kt:42)"
        assertEquals(input, CrashRedactor.redact(input))
    }
}
