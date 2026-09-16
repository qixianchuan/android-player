package com.atomcode.androidplayer.kernel

import android.content.Context
import com.atomcode.androidplayer.BuildConfig

/**
 * 内核工厂（V0.4 起播放运行在 PlaybackService，Activity 经 MediaController 驱动）。
 * V0.5：加 ijk 第二内核；**R51 起开关来源改为 Gradle 属性**（06 草案 §五：换内核只改一处）。
 *
 * 换内核：
 * ```
 * ./gradlew assembleDebug                 # 默认 media3
 * ./gradlew assembleDebug -Pkernel=ijk    # ijk 内核（自动恢复打包 ijk 的 native 库）
 * ```
 *
 * 为什么不再用 `const val`（R51，见 docs/notes/r51-code-review.md F8）：
 * 编译期常量让 R8 把 `IjkPlayerKernel` 整个类当死代码删掉（这一步是对的），
 * **但 native 库不归 R8 管**——`USE_MEDIA3 = true` 的包里照样躺着 13.6MB 的 `libijk*.so`，
 * 占 release APK 的 76%。把开关提成 Gradle 属性后，代码侧的内核选择与 native 打包策略同源，
 * 不会再出现"改了源码开关、打包策略没跟上"的脱节（那种脱节会让 ijk 构建产出
 * 能编译、一运行就 UnsatisfiedLinkError 的包）。
 */
object KernelFactory {

    /** 内核选择：true = Media3（主，支持后台 Service/断点/PiP 全家桶）；false = ijk（本地直连）。
     *  来源是 `-Pkernel=`（默认 media3），经 BuildConfig 注入——请勿直接改此值。 */
    val USE_MEDIA3: Boolean = BuildConfig.USE_MEDIA3_KERNEL

    fun create(context: Context): KernelPlayer =
        if (USE_MEDIA3) Media3ControllerKernel(context) else IjkPlayerKernel(context)
}
