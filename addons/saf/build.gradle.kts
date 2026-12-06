plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.saf"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.saf"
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

// SAF needs the platform document provider plus the host's core types; the
// location records arrive from the host at world-creation time.
dependencies {
    compileOnly(project(":addon-api"))
    compileOnly("androidx.documentfile:documentfile:1.0.1")
    compileOnly(platform("androidx.compose:compose-bom:2024.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
}
