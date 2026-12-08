plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.furryr.file.addon.api"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

// The one plugin-facing contract module: renderer/page/tab/home API, addon
// registration, execution and location contracts.
dependencies {
    api(project(":core"))
    api(platform("androidx.compose:compose-bom:2025.10.00"))
    api("androidx.activity:activity-compose:1.9.3")
    api("androidx.compose.animation:animation")
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.material3:material3")
    api("androidx.compose.runtime:runtime")
    api("androidx.compose.ui:ui")
}
