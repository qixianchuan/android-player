# R37 混淆规则（docs/notes/release.md）
# 自有代码无反射/JNI/Parcelable（内核选择由 BuildConfig.USE_MEDIA3_KERNEL 决定，
# 经 Gradle -Pkernel= 注入、R8 常量折叠，非反射查找），故只需 keep 第三方 JNI/SDK 边界；
# media3 与 play-services-cast
# 自带 consumer rules，无需重复。

# ---- ijkplayer：native 层经 JNI 反向调用 Java（native_track_info / 消息机制）----
-keep class tv.danmaku.ijk.media.player.** { *; }
-dontwarn tv.danmaku.ijk.media.**

# ---- Media3 自定义 View 绑定（PlayerView 在 XML 中实例化，AAPT 已 keep；
#      asphalt: exoplayer-ext 无使用，防 dontwarn 噪音）----
-dontwarn androidx.media3.decoder.**

# ---- 保留行号便于 release 崩溃堆栈回溯（mapping.txt 随发布归档）----
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
