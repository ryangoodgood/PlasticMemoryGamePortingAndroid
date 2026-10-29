plugins {
    id("com.android.application")
    // AGP 9 内置 Kotlin，不要重复声明 org.jetbrains.kotlin.android
}

android {
    namespace = "com.plamemo.player"
    compileSdk {
        version = release(37)
    }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.plamemo.player"
        minSdk = 21          // Android 5.0+
        targetSdk = 34       // 行为按 Android 14，规避 15+ 的新限制
        versionCode = 1
        versionName = "0.1"
        // x86_64 = 模拟器（Android Studio AVD 基本都是它）。
        // 没有它 System.loadLibrary 会失败 ⇒ 播放器照常跑但没声音（见 Atrac9.available）
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        noCompress += listOf("bin", "webp", "mp4", "json", "opus", "at9", "psb", "vag")
    }

    // 单 APK：assets 与 psv 两棵树的根合并进 assets/
    // `-Plite=1`：打"只带界面资源"的瘦包（motion/config/webp，不含 604 MB movie 与 431 MB psv 音频），
    // 方便真机快速跑一遍 UI；默认仍是全量包。
    val lite = (project.findProperty("lite") as String?) == "1"
    // assets_eluna 单独一棵树：E-mote 角色模型（26 MB）瘦包/全量包都要带。
    if (lite) sourceSets["main"].assets.srcDirs("src/main/assets", "../../assets_lite", "../../assets_eluna")
    else sourceSets["main"].assets.srcDirs("src/main/assets", "../../assets", "../../psv", "../../assets_eluna")

    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
}
