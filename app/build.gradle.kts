plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 고정 서명 키스토어(저장소에 함께 보관).
// v1.0.0~v1.0.1은 디버그 키/외부 릴리스 키가 섞여 서명이 달라졌고, 그 때문에 업데이트 설치 시
// "서명이 다른 앱" 으로 충돌이 났다. v1.0.2부터는 아래 키스토어 하나로 debug·release 를 모두
// 서명해, 이후 버전은 초기화 없이 덮어 설치할 수 있다.
//   alias kdind · storepass/keypass kdind2026! · RSA 2048 · validity 10000일
val fixedKeystore = file("keystore/kdind-signing.jks")
val fixedKeystoreExists = fixedKeystore.exists()

android {
    namespace = "com.company.streamdeckkiosk"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.company.streamdeckkiosk"
        minSdk = 26
        targetSdk = 34
        versionCode = 10
        versionName = "1.1.0"
    }

    signingConfigs {
        if (fixedKeystoreExists) {
            create("kdind") {
                storeFile = fixedKeystore
                storePassword = System.getenv("KIOSK_STORE_PASSWORD") ?: "kdind2026!"
                keyAlias = System.getenv("KIOSK_KEY_ALIAS") ?: "kdind"
                keyPassword = System.getenv("KIOSK_KEY_PASSWORD") ?: "kdind2026!"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // 디버그 APK도 같은 인증서로 서명해 릴리스 APK와 서로 덮어 설치할 수 있게 한다.
            signingConfig = signingConfigs.findByName("kdind")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("kdind")
        }
    }

    buildFeatures {
        viewBinding = true
        // 자동 업데이트가 현재 버전(BuildConfig.VERSION_CODE)을 비교해야 하므로 켠다.
        buildConfig = true
    }

    testOptions {
        // DLP 규칙 단위 테스트가 Android 프레임워크 없이 돌도록 한다.
        unitTests.isReturnDefaultValues = true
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
    testImplementation("junit:junit:4.13.2")
    // 단위 테스트에서 실제 JSONObject 를 쓰기 위해(기기 런타임에는 Android 내장 org.json 사용)
    testImplementation("org.json:json:20240303")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
}
