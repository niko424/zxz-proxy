plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zyxproxy.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zyxproxy.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.1.0"
        multiDexEnabled = true
        ndk {
            abiFilters += "arm64-v8a"
        }
        buildConfigField("String", "DASHBOARD_URL", "\"https://nikozyxofficial.my.id/dashboard.php\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs.useLegacyPackaging = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.multidex:multidex:2.0.1")
}
