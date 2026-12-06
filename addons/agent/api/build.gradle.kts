plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.furryr.file.agent.api"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// The agent's public model and callback contract. The engine (`:agent`) and its
// consumers (app settings UI, hub plugin) share this package without pulling the
// implementation into a plugin API.
dependencies {
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    compileOnly(project(":core"))
    compileOnly(project(":addon-api"))
    compileOnly(project(":addons:daemon-api"))
    compileOnly(project(":proto"))
}
