plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.apk"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.apk"
        minSdk = 26
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    lint { disable += "ExpiredTargetSdkVersion" }
}

dependencies {
    compileOnly(project(":addon-api"))
    compileOnly(project(":core"))
    compileOnly(project(":apk-format"))
    implementation(project(":addons:apk-api"))
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.compose.runtime:runtime")
    compileOnly("androidx.core:core-ktx:1.13.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
