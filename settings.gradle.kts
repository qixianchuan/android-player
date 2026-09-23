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
        // R57：content 限定只解析 ijk 构件组（唯一从这拿的组）——无限定镜像可应答
        // 任意构件坐标，是供应链劫持面。注意 includeGroup 是精确匹配（非前缀），
        // 组名必须是完整的 tv.danmaku.ijk.media
        maven {
            url = uri("https://maven.aliyun.com/repository/jcenter")
            content {
                includeGroup("tv.danmaku.ijk.media")
            }
        }
    }
}

rootProject.name = "android-player"
include(":app")
