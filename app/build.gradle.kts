plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun env(name: String) = (System.getenv(name) ?: "").trim()

android {
    namespace = "kr.ginseng.alert"
    compileSdk = 34

    defaultConfig {
        applicationId = "kr.ginseng.alert"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        buildConfigField("String", "VWORLD_KEY", "\"${env("VWORLD_KEY")}\"")
        buildConfigField("String", "SUPABASE_URL", "\"${env("SUPABASE_URL")}\"")
        buildConfigField("String", "SUPABASE_KEY", "\"${env("SUPABASE_KEY")}\"")
    }

    signingConfigs {
        getByName("debug") {
            // 고정 키: 새 버전을 지우지 않고 덮어 설치할 수 있게 함 (시연용)
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.osmdroid:osmdroid-android:6.1.20")
}
