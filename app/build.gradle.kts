plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 릴리스 서명: keystore/release.jks 가 있으면 서명된 APK를 만들고, 없으면 디버그 APK만 사용합니다.
val keystoreFile = rootProject.file("keystore/release.jks")

android {
    namespace = "com.company.streamdeckkiosk"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.company.streamdeckkiosk"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (keystoreFile.exists()) {
            create("release") {
                storeFile = keystoreFile
                storePassword = System.getenv("KIOSK_STORE_PASSWORD") ?: "kiosk1234"
                keyAlias = System.getenv("KIOSK_KEY_ALIAS") ?: "kiosk"
                keyPassword = System.getenv("KIOSK_KEY_PASSWORD") ?: "kiosk1234"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        viewBinding = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
}
