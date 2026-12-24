// Maven Central 对 GitHub Actions 会限流(429)。Gradle 只在 404 时换下一个仓库,限流时不会兜底,
// 所以 CI 上先走 Maven Central 的 GCS 镜像;本机照旧先走 Maven Central,镜像只在找不到时兜底(有的网络连不上 GCS)。
// settings 里 pluginManagement 先于别的块单独求值,两处各自判断。
pluginManagement {
    val gcs = "https://maven-central.storage-download.googleapis.com/maven2/"
    val ci = System.getenv("CI") == "true"
    repositories {
        google()
        if (ci) maven(gcs)
        mavenCentral()
        if (!ci) maven(gcs)
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    val gcs = "https://maven-central.storage-download.googleapis.com/maven2/"
    val ci = System.getenv("CI") == "true"
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (ci) maven(gcs)
        mavenCentral()
        if (!ci) maven(gcs)
    }
}
rootProject.name = "Mika"
include(":core", ":app")
// LSPosed 模块:跑在目标 App 里,替 Mika 让证书校验通过、记应用层明文。单独一个 APK,不随主 APK 发布。
include(":companions:mika-hook")
