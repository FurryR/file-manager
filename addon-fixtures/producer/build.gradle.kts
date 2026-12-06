plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.fixture.producer"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.fixture.producer"
        minSdk = 26
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"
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

dependencies {
    compileOnly(project(":addon-api"))
}
