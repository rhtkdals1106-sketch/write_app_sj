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
        versionName = "0.1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("fixed")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
