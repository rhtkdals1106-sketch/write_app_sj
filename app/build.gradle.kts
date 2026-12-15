plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sj.writeapp"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sj.writeapp"
        minSdk = 29
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.2." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        ndk { abiFilters += "arm64-v8a" }      // 탭·폰용만 넣어 용량을 줄임
    }

    // 고정 서명키: 새 버전을 지우지 않고 덮어 설치할 수 있게 함
    signingConfigs {
        create("fixed") {
            storeFile = file("sj.keystore")
            storePassword = "writeapp"
            keyAlias = "sj"
            keyPassword = "writeapp"
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("fixed")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.google.mlkit:digital-ink-recognition:18.1.0")      // 손글씨 → 텍스트
    implementation("com.google.android.gms:play-services-auth:21.2.0")     // 구글 로그인(Drive 동기화)
}
