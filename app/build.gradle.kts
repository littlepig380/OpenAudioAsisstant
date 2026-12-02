import java.util.Properties

plugins {
    id("com.android.application")
}

// 可选的本机签名：将 openaudio-signing.jks 放在项目根目录，并在 local.properties
//（已被 .gitignore 忽略）中配置以下键；未配置时 debug 使用 Android 默认调试签名，
// release 输出未签名 APK，均可正常编译：
//   openaudio.storePassword=...
//   openaudio.keyAlias=openaudio
//   openaudio.keyPassword=...（缺省同 storePassword）
val localProperties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val signingKeystore = rootProject.file("openaudio-signing.jks")
val signingStorePassword = localProperties.getProperty("openaudio.storePassword")
val hasUnifiedSigning = signingKeystore.exists() && !signingStorePassword.isNullOrBlank()

android {
    namespace = "com.openaudio.assistant"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    // 统一签名仅在提供本机密钥库和口令时启用
    signingConfigs {
        if (hasUnifiedSigning) {
            create("unified") {
                storeFile = signingKeystore
                storePassword = signingStorePassword
                keyAlias = localProperties.getProperty("openaudio.keyAlias") ?: "openaudio"
                keyPassword = localProperties.getProperty("openaudio.keyPassword") ?: signingStorePassword
            }
        }
    }

    defaultConfig {
        applicationId = "com.openaudio.assistant"
        minSdk = 28          // Android 9 (API 28)
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        // 仅打包 arm64-v8a，减小体积
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        debug {
            if (hasUnifiedSigning) signingConfig = signingConfigs.getByName("unified")
        }
        release {
            isMinifyEnabled = false
            if (hasUnifiedSigning) signingConfig = signingConfigs.getByName("unified")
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
