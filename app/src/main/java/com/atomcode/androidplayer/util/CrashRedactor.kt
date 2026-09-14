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
 * 有意**不**处理应用包名与文件名：它们是公开信息且是定位问题的关键线索。
 */
object CrashRedactor {

    private val MULTI_USER = Regex("""(/data/user/)\d+(/)""")
    private val EMULATED_USER = Regex("""(/storage/emulated/)\d+(/)""")
    private val HOST_HOME = Regex("""([A-Za-z]:\\Users\\)[^\\]+(\\?)""")

    fun redact(text: String): String = text
        .replace(MULTI_USER) { m -> m.groupValues[1] + "<id>" + m.groupValues[2] }
        .replace(EMULATED_USER) { m -> m.groupValues[1] + "<id>" + m.groupValues[2] }
        .replace(HOST_HOME) { m -> m.groupValues[1] + "<user>" + m.groupValues[2] }
}
