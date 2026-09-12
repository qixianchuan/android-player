plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.atomcode.androidplayer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.atomcode.androidplayer"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
