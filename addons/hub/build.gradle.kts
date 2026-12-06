plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.hub"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.hub"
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
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    lint { disable += "ExpiredTargetSdkVersion" }
}

// The hub is transport over the host's daemon/agent/uds/proto contracts.
dependencies {
    compileOnly(project(":addon-api"))
    compileOnly(project(":addons:daemon-api"))
    implementation(project(":addons:hub-api"))
    compileOnly(project(":addons:agent-api"))
    compileOnly(project(":core"))
    compileOnly(project(":proto"))
    compileOnly(project(":uds"))
}
