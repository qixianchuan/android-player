package com.atomcode.androidplayer

import android.app.Application
import android.util.Log
import com.atomcode.androidplayer.util.CrashRedactor
import java.io.File

/**
 * 应用入口（R24，服务 V0.9 稳定性）：
 * - 全局崩溃捕获：栈 + 线程 + 版本写入 cacheDir/crash/crash_<ts>.txt，
 *   下次启动可读取回传（MVP：手动取文件）；随后交还默认 handler（保持系统崩溃流程）
 * - R50：落盘前经 [CrashRedactor] 脱敏（绝对路径/多用户号/宿主用户名 → 占位符），
 *   使日志本地留存与将来接入上报通道都不携带环境细节；类名行号保持原样以便定位
 * - BuildConfig 由 buildFeatures.buildConfig 开启
 */
class PlayerApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val dir = File(cacheDir, "crash").apply { mkdirs() }
                File(dir, "crash_${System.currentTimeMillis()}.txt").writeText(
                    buildString {
                        appendLine("thread=${thread.name}")
                        appendLine("version=${packageManager.getPackageInfo(packageName, 0).versionName}")
                        // R62：双内核构建同号（仅 release 带 -ijk 后缀），崩溃文件加内核标识行，
                        // 排障时不再靠猜产物来源
                        appendLine("kernel=${BuildConfig.KERNEL_NAME}")
                        appendLine(CrashRedactor.redact(Log.getStackTraceString(throwable)))
                    }
                )
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
