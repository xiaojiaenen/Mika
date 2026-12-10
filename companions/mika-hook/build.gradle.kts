// Mika 的 LSPosed 模块:Mika 是普通 App,进不了别的进程;这个模块跑在目标 App 里,替 Mika 做两件事:
//   1. 让目标 App 信任 Mika 抓包时现签的证书(证书固定也过);
//   2. 把 App 自己那层加解密的明文记下来(Mika 从外部只看得见 TLS,看不见应用层)。
// 模块不自己抓包:引流和记录都在 Mika 侧(root_capture),这里只负责"让 App 配合"。
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.wangzan101.mika.hook"
    compileSdk = 36

    defaultConfig {
        // 和 Mika 同一个 applicationId 前缀便于识别,但它是独立的模块 APK
        applicationId = "com.wangzan101.mika.hook"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    // 模块只有一份 dex、没有 native 库;LSPosed 要求模块 APK 声明 xposed 元数据
    packaging {
        resources {
            excludes += listOf("META-INF/*.version", "kotlin/**", "DebugProbesKt.bin")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // libxposed API 102:compileOnly,运行时由 LSPosed 提供
    compileOnly(libs.libxposed.api)
    compileOnly(libs.libxposed.`interface`)
    compileOnly(libs.libxposed.annotation)
    // 跨进程配置通道(RemotePreferences)
    compileOnly(libs.libxposed.service)

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":core")))
}
