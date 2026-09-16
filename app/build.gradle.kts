import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// R28 发布签名：凭据放 local.properties（gitignored），未配置时 release 用默认行为
val releaseProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// R51 内核开关的**单一事实来源**：`-Pkernel=media3|ijk`（默认 media3）。
// 它同时驱动两件事，从而不会脱节：
//   ① buildConfigField → KernelFactory.USE_MEDIA3（代码侧选内核）
//   ② packaging.jniLibs.excludes → 是否打包 ijk 的 .so（native 侧）
// 背景：此前开关是 KernelFactory 里的 `const val`，而 native 库不归 R8 管——USE_MEDIA3=true 时
// R8 已把 IjkPlayerKernel 整个类删掉，包里却仍背着 13.6MB 的 libijk*.so（占 release APK 76%）。
// 详见 docs/notes/r51-code-review.md F8。
val kernelName = (findProperty("kernel") as String?)?.lowercase() ?: "media3"
require(kernelName == "media3" || kernelName == "ijk") {
    "未知的 -Pkernel=$kernelName（可选：media3 / ijk）"
}
val useMedia3Kernel = kernelName == "media3"

android {
    namespace = "com.atomcode.androidplayer"
    // R30 平台合规：Google Play 自 2026-08-31 起新提交须 targetSdk 36（存量 ≥35）
    compileSdk = 36

    defaultConfig {
        applicationId = "com.atomcode.androidplayer"
        minSdk = 24
        targetSdk = 36
        versionCode = 2
        versionName = "1.2.0"
        // R51：内核开关经 BuildConfig 注入（KernelFactory 读它）——与下面的 jniLibs 排除同源
        buildConfigField("boolean", "USE_MEDIA3_KERNEL", useMedia3Kernel.toString())
    }

    packaging {
        jniLibs {
            // R51：Media3 内核下 ijk 的 native 库是纯死载荷（R8 已删掉 IjkPlayerKernel 整个类），
            // 排除后 release APK 由 18.0MB 降到约 4.4MB。传 -Pkernel=ijk 构建 ijk 版本时自动恢复打包。
            // 注意：只排除 .so；ijk 的 Java 层保留——IjkPlayerKernel.kt 仍要能编译（见 r51-code-review.md F8）。
            if (useMedia3Kernel) {
                excludes += "lib/**/libijk*.so"
            }
        }
    }

    signingConfigs {
        create("release") {
            val storeFilePath = releaseProps.getProperty("RELEASE_STORE_FILE")
            if (storeFilePath != null) {
                storeFile = rootProject.file(storeFilePath)
                storePassword = releaseProps.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = releaseProps.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = releaseProps.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
    }

    lint {
        // R41 基线：media3 @UnstableApi 存量 65 处锁进 baseline，新增问题仍按 Error 拦截
        baseline = file("lint-baseline.xml")
        abortOnError = true
    }

    buildTypes {
        release {
            // R37 混淆开启：R8 keep 规则见 proguard-rules.pro（ijk JNI 边界 + 行号保留）；
            // 真机冒烟清单见 docs/notes/release.md
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseProps.getProperty("RELEASE_STORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        // R25：PlaybackException 构造内部调 SystemClock.elapsedRealtime，
        // 单测 stub 返回默认值（0）即可，不需要 Robolectric
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // R25：内核桥纯逻辑单测（stateOf/translateError 无 Android 依赖）
    testImplementation(libs.junit)
    // R39：Robolectric 4.16（支持 SDK 36）——PositionStore 的 SharedPreferences 路径
    // 只有它能在 JVM 上真跑；无 Android 基建的纯逻辑测试仍走 JUnit（R33 决策不变）
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core) // ApplicationProvider

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)

    // Media3 (ExoPlayer) —— 学习文档 docs/learning/02 对应的实现
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource)
    // R32a 官方抽帧：网络流进度缩略图（media3-inspector-frame，1.10+ 拆分出的新模块）
    implementation(libs.media3.inspector.frame)
    implementation(libs.media3.common)
    // Cast 投屏（R15）：media3-cast 的 CastPlayer 适配为第三内核
    implementation(libs.media3.cast)
    implementation(libs.play.services.cast.framework)
    // ijkplayer 第二内核（V0.5）：java 层 + 三种 ABI 的 so
    implementation(libs.ijkplayer.java)
    implementation(libs.ijkplayer.armv7a)
    implementation(libs.ijkplayer.arm64)
    implementation(libs.ijkplayer.x8664)
}
