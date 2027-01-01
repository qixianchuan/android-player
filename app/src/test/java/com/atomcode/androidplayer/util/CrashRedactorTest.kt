package com.atomcode.androidplayer.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R50 崩溃日志脱敏纯逻辑单测（CrashRedactor）；R51 补宿主家目录的 Unix 形态与防误伤守卫。
 *
 * 契约：只掩多用户编号与宿主/构建机家目录用户名（Windows `C:\Users\`、Linux `/home/`、
 * macOS `/Users/`）；包名/文件名/类名行号原样保留（可定位性优先）。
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

    // —— R51：宿主家目录补齐 Unix 形态（CI 是 ubuntu、开发者可能用 macOS） ——

    @Test
    fun `linux home directory name is masked`() {
        val out = CrashRedactor.redact("at org.gradle.Worker.run(/home/runner/work/android-player/a.kt:3)")
        assertEquals("at org.gradle.Worker.run(/home/<user>/work/android-player/a.kt:3)", out)
    }

    @Test
    fun `macos home directory name is masked`() {
        val out = CrashRedactor.redact("File not found: /Users/alice/proj/src/Foo.kt")
        assertEquals("File not found: /Users/<user>/proj/src/Foo.kt", out)
    }

    @Test
    fun `windows home directory is masked case insensitively`() {
        assertEquals(
            """c:\users\<user>\app\build""",
            CrashRedactor.redact("""c:\users\<user>\app\build"""),
        )
    }

    @Test
    fun `app side directory literally named home is not over-redacted`() {
        // 回归守卫：/storage/emulated/0/home/... 是应用侧路径，不能被 Unix 家目录规则误伤
        assertEquals(
            "/storage/emulated/<id>/home/video.mp4",
            CrashRedactor.redact("/storage/emulated/0/home/video.mp4"),
        )
    }

    @Test
    fun `plain stack trace without device identifiers is untouched`() {
        val input = "java.lang.IllegalStateException: boom\n\tat com.atomcode.Foo.bar(Foo.kt:42)"
        assertEquals(input, CrashRedactor.redact(input))
    }

    // —— R53：跨行吞栈回归守卫 + URL 凭据脱敏 ——

    @Test
    fun `windows path at line end must not swallow next stack frame`() {
        // 回归守卫：旧正则 [^\\]+ 可跨行匹配，行尾路径把下一行整段吞进 <user>
        val input = "Caused by path C:\\Users\\<user>\n\tat com.atomcode.Foo.bar(Foo.kt:42)"
        val out = CrashRedactor.redact(input)
        assertEquals("Caused by path C:\\Users\\<user>\n\tat com.atomcode.Foo.bar(Foo.kt:42)", out)
        assertTrue(out.contains("com.atomcode.Foo.bar")) // 栈帧必须原样保留
    }

    @Test
    fun `windows path without trailing separator masks name only`() {
        assertEquals("dir C:\\Users\\<user>", CrashRedactor.redact("dir C:\\Users\\<user>"))
    }

    @Test
    fun `mixed separator windows path keeps structure after username`() {
        // R62 C6 回归守卫：JVM/Gradle 报错里 `c:\Users\<user>/Desktop/...` 这种混合分隔符
        // 是常见形态——旧字符类 [^\r\n\\]+ 不含 /，用户名段会一路吃到行尾，
        // 把整段路径结构连类名/行号一起塞进 <user>，违反"保留可定位性"第一原则
        val out = CrashRedactor.redact("at Worker.run(C:\\Users\\<user>/Desktop/code/Foo.kt:42)")
        assertEquals("at Worker.run(C:\\Users\\<user>/Desktop/code/Foo.kt:42)", out)
        assertTrue(out.contains("Foo.kt:42"))
    }

    @Test
    fun `url embedded credentials are masked but host kept`() {
        val input = "java.net.UnknownHostException: https://admin:secret123@nas.local:5000/video/hls.m3u8"
        val out = CrashRedactor.redact(input)
        assertEquals(
            "java.net.UnknownHostException: https://<credentials>@nas.local:5000/video/hls.m3u8",
            out,
        )
        assertFalse(out.contains("admin"))
        assertFalse(out.contains("secret123"))
        assertTrue(out.contains("nas.local")) // host 保留（可定位性）
    }

    @Test
    fun `url without credentials is untouched`() {
        val input = "https://example.com:8080/path?token=abc"
        assertEquals(input, CrashRedactor.redact(input))
    }
}
