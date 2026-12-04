plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.plcstudy.netscan"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.plcstudy.netscan"
        minSdk = 26
        targetSdk = 36
        // GitHub Actions 에서는 실행 번호로 자동 증가 (Play 스토어는 올릴 때마다 versionCode 가 커야 함)
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 2
        versionName = "1.1"
    }

    // 고정된 디버그 서명 키: 새로 빌드한 APK를 기존 앱 위에 바로 덮어 설치할 수 있게 함
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // Play 스토어 업로드 키: GitHub Secrets 로 넘겨받음 (저장소에는 키를 넣지 않음)
        create("release") {
            val ks = System.getenv("UPLOAD_KEYSTORE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("UPLOAD_KEYSTORE_PASSWORD")
                keyAlias = "upload"
                keyPassword = System.getenv("UPLOAD_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("UPLOAD_KEYSTORE") != null)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
