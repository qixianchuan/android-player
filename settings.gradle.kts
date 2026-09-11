pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // ijkplayer 0.8.8 当年只发布在 jcenter（已关站），Maven Central 无此构件，
        // 走阿里云 jcenter 镜像兜底（对 google()/central 已有构件无影响，仅兜底）
        maven { url = uri("https://maven.aliyun.com/repository/jcenter") }
    }
}

rootProject.name = "android-player"
include(":app")
