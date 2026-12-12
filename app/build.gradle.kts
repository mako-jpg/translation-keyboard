plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// GitHub Actions のビルド番号をバージョンにする（上書きインストールできるように毎回増える）
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "jp.mako.kohelper"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.mako.kohelper"
        minSdk = 29
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"

        // Galaxy（arm64）向けだけにして、APKを軽くする（約69MB→約23MB）
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // 個人用に手元で入れるアプリなので、いつも同じ鍵で署名する
    // （今まで入れたものと同じ鍵なので、新しいAPKをそのまま上書きインストールできる）
    signingConfigs {
        create("personal") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        // 普段使う版：デバッグ（中身をのぞける設定）を切った通常版
        release {
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("personal")
        }
        debug {
            signingConfig = signingConfigs.getByName("personal")
        }
    }

    lint {
        // 個人用アプリなので、ビルドを止めるのは本当にまずいものだけにする
        abortOnError = false
        checkReleaseBuilds = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    // スマホの中で動く無料の翻訳（Google翻訳のオフラインモードと同じモデル）
    implementation("com.google.mlkit:translate:17.0.3")
}
