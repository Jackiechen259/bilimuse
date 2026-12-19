// CI 可通过环境变量 BILIMUSE_MAVEN_MIRROR 指定 Maven Central 镜像（例如 Google 托管镜像）以避开限流；
// 本地默认不设置，仓库顺序保持不变。
pluginManagement {
    val mavenMirror = System.getenv("BILIMUSE_MAVEN_MIRROR")?.takeIf { it.isNotBlank() }
    repositories {
        if (mavenMirror != null) maven(mavenMirror)
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    val mavenMirror = System.getenv("BILIMUSE_MAVEN_MIRROR")?.takeIf { it.isNotBlank() }
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (mavenMirror != null) maven(mavenMirror)
        google()
        mavenCentral()
    }
}

rootProject.name = "BiliMuse"
include(":app")
