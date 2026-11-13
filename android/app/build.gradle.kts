plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aiaa4435.camera"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.aiaa4435.camera"
        minSdk = 26
        targetSdk = 34
        versionCode = 24
        versionName = "P4-v5"

        // 只打包真机架构：ML Kit 的 native 库每个 ABI 约 6~12 MB，
        // 四个 ABI 全打进去 APK 会到 52 MB；去掉 x86/x86_64（模拟器专用）能省 23 MB。
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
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
}

dependencies {
    val camerax = "1.3.1"
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // 注意：不引入物体检测模型（ML Kit object-detection / MediaPipe object detection）。
    // 实拍验证过：COCO 80 类覆盖不了用户拍的日常物品（笔记本会被说成"书"或"电视"），
    // 说错名称比不说更伤信任。改用显著性检测（纯算法，零依赖）。

    testImplementation("junit:junit:4.13.2")
}
