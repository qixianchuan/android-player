# R62：ijk 内核专属混淆规则——仅当 -Pkernel=ijk 时由 build.gradle.kts 条件追加。
# 背景：media3 构建里 IjkPlayerKernel 整个类被 R8 删除（USE_MEDIA3_KERNEL 常量折叠），
# 这组 keep 却仍会让 R8 保留 tv.danmaku.ijk 全部 Java 层（只要类在 classpath 上 keep 就生效），
# 拆出来随开关注入后 media3 构建才能真正删干净，规则也不再给用不着的类放行。

# ---- ijkplayer：native 层经 JNI 反向调用 Java（native_track_info / 消息机制）----
-keep class tv.danmaku.ijk.media.player.** { *; }
-dontwarn tv.danmaku.ijk.media.**
