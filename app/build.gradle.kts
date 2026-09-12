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
