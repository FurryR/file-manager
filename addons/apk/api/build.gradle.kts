plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.furryr.addon.apk.api"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

// APK facts, the shared details dialog and its action set. The app's installed
// app browser and the APK opener plugin both render this one dialog.
dependencies {
    compileOnly(project(":addon-api"))
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
    compileOnly("androidx.core:core-ktx:1.13.1")
}
