pluginManagement {
    repositories {
        google()
        mavenCentral()
        // Maven Central 偶尔对 GitHub Actions 限流/超时，GCS 镜像兜底
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Maven Central 偶尔对 GitHub Actions 限流/超时，GCS 镜像兜底
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
    }
}
rootProject.name = "Mika"
include(":core", ":app")
// LSPosed 模块:跑在目标 App 里,替 Mika 让证书校验通过、记应用层明文。单独一个 APK,不随主 APK 发布。
include(":companions:mika-hook")
