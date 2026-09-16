package com.atomcode.androidplayer.util

/**
 * 崩溃栈脱敏（R50，服务 r45 未修复项 §6）。
 *
 * 目标：崩溃日志在**本地留存**或**将来接上报通道**时都不携带设备级标识，
 * 同时保留路径结构与类名/行号（可定位性优先——脱敏不得妨碍排障）。
 *
 * 只掩两类设备标识（其余原样）：
 * - 多用户编号：`/data/user/0/` → `/data/user/<id>/`，`/storage/emulated/0/` → `/storage/emulated/<id>/`
 * - 宿主/构建机用户名：`C:\Users\ASUS\` → `C:\Users\<user>\`（JVM 与测试栈里常见）
 *
 * R51 补：宿主路径此前只覆盖 Windows 形态，而 CI 是 ubuntu、开发者也可能用 macOS——
 * `/home/<name>/`、`/Users/<name>/` 同样会带出用户名。现补齐两种 Unix 家目录形态，
 * 并把 Windows 形态改为大小写不敏感（`c:\users\` 同样会被掩）。
 *
 * 有意**不**处理应用包名与文件名：它们是公开信息且是定位问题的关键线索。
 */
object CrashRedactor {

    private val MULTI_USER = Regex("""(/data/user/)\d+(/)""")
    private val EMULATED_USER = Regex("""(/storage/emulated/)\d+(/)""")

    /** Windows 家目录（大小写不敏感：路径在栈里可能被规范化成小写盘符/目录名） */
    private val HOST_HOME_WINDOWS =
        Regex("""([A-Za-z]:\\Users\\)[^\\]+(\\?)""", RegexOption.IGNORE_CASE)

    /**
     * Unix 家目录：`/home/<name>/`（Linux/CI）与 `/Users/<name>/`（macOS）。
     *
     * 用 `(^|[\s(])` 锚定到**路径起点**（行首、空白后、栈帧左括号后）——不加锚会把
     * `/storage/emulated/0/home/video.mp4` 这类"恰好有 home 目录段"的应用侧路径误伤，
     * 那会掩掉文件名片段、损害可定位性（脱敏不得妨碍排障是本类的第一原则）。
     */
    private val HOST_HOME_UNIX = Regex("""(^|[\s(])(/(?:Users|home)/)[^/\s]+""")

    fun redact(text: String): String = text
        .replace(MULTI_USER) { m -> m.groupValues[1] + "<id>" + m.groupValues[2] }
        .replace(EMULATED_USER) { m -> m.groupValues[1] + "<id>" + m.groupValues[2] }
        .replace(HOST_HOME_WINDOWS) { m -> m.groupValues[1] + "<user>" + m.groupValues[2] }
        .replace(HOST_HOME_UNIX) { m -> m.groupValues[1] + m.groupValues[2] + "<user>" }
}
