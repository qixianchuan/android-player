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
        // v1.3（R45~R63 累计 60 个提交）：
        // versionCode 2 → 3。**此前 versionCode 从 V0.1 初始提交起一直是 2，60 个提交未动**，
        // 后果是应用商店/系统拒绝同 versionCode 覆盖安装（无法更新），
        // 而 versionName 却随 CHANGELOG 段落一路写到 v1.2.1 —— 三个层面口径脱节。
        // 故 v1.3 一并对齐三者：versionCode / versionName / git tag / CHANGELOG 段。
        // 约定：每个带 tag 的版本必须同时抬 versionCode（否则覆盖安装不了），
        // 功能轮里**不**改版本号，升级只在打 tag 的那一轮做（R62 注释里那条规矩的补齐）。
        versionCode = 3
        versionName = "1.3.0"
        // R51：内核开关经 BuildConfig 注入（KernelFactory 读它）——与下面的 jniLibs 排除同源
        buildConfigField("boolean", "USE_MEDIA3_KERNEL", useMedia3Kernel.toString())
        // R62：内核名也注入——崩溃日志/产物后缀用它标识构建来源，双内核包同号时不再混淆
        buildConfigField("String", "KERNEL_NAME", "\"$kernelName\"")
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
        // lint 基线：存量 68 处（R70 清理随抽离失配的 6 条并校准确认：实际 74→68；见 notes/r70-mainactivity-split.md），
        // 新增问题仍按 Error 拦截；确有必要单点豁免用 @SuppressLint 就地注明理由（R51 约定）
        baseline = file("lint-baseline.xml")
        abortOnError = true
        // R62：依赖"有更新"提醒不当质量问题——版本由 libs.versions.toml 钉住、升级走专轮
        //（见 media3-1.11-upgrade.md），故显式关闭而非堆进 baseline（baseline 里曾有 6 条重复条目）
        disable += "GradleDependency"
    }

    buildTypes {
        release {
            // R37 混淆开启：R8 keep 规则见 proguard-rules.pro（行号保留）与按开关注入的
            // proguard-ijk.pro；真机冒烟清单见 docs/notes/release.md
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // R62：ijk 的 keep 规则随开关注入——media3 构建不再携带它管不着的类的规则；
            // 产物版本名加 -ijk 后缀，与 media3 包同号也不混淆（崩溃日志另有 KERNEL_NAME 行）
            if (!useMedia3Kernel) {
                proguardFiles("proguard-ijk.pro")
                versionNameSuffix = "-ijk"
            }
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
        // R62 口径更新（原 R25 理由已过期）：当时是为 PlaybackException 构造里的
        // SystemClock stub；R39 引入 Robolectric 后真 Android 路径已能真跑，但
        // returnDefaultValues 仍需保留——JUnit 纯逻辑用例（Media3EventBridge/TrackSelectionMapper 等）
        // 构造/引用 media3 类时依赖它把未 mock 的平台方法降级为默认值而非抛 RuntimeException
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
