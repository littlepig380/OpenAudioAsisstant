plugins {
    id("com.android.application")
}

android {
    namespace = "com.openaudio.assistant"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    // 项目统一签名：无论哪台电脑编译，产物签名一致，跨机器可覆盖升级（keystore 随仓库提交）
    signingConfigs {
        create("unified") {
            storeFile = rootProject.file("openaudio-signing.jks")
            storePassword = "REDACTED"
            keyAlias = "openaudio"
            keyPassword = "REDACTED"
        }
    }

    defaultConfig {
        applicationId = "com.openaudio.assistant"
        minSdk = 28          // realme 1 = Android 9 (API 28)
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        // 只打 arm64-v8a，减小体积（realme 1 为 arm64 设备）
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("unified")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("unified")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Kotlin 由 AGP 9 内置支持（jvmTarget 自动对齐 compileOptions）
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    // HTTP 客户端（三段云 API 全部用它）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 协程（状态机与异步网络）
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // sherpa-onnx 本地唤醒词引擎（KWS）
    implementation(files("libs/sherpa-onnx-2.0.2.aar"))
}
