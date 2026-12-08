plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.remote"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.remote"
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

// Location records come from the host; the wire libraries are still on the host
// classpath while the rest of the remote providers live in :provider.
dependencies {
    compileOnly(project(":addon-api"))
    implementation(project(":addons:remote-api"))
    compileOnly("commons-net:commons-net:3.13.0")
    compileOnly("com.github.mwiede:jsch:2.28.5")
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
