plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.container"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.container"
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

// proot ships as this plugin's payload; ProotInstaller reads App.nativeDir().
val nativeOwnerDir = rootProject.layout.projectDirectory.dir("native/build/owners/container")
val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }

val stageContainerNative = tasks.register<Sync>("stageContainerNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(nativeOwnerDir) {
        addonAbis.forEach { include("$it/libproot.so") }
    }
    into(layout.buildDirectory.dir("generated/containerAssets/lib"))
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/containerAssets"))
}
tasks.named("preBuild").configure { dependsOn(stageContainerNative) }

// Containers are a lifecycle service the host owns; the plugin maps that
// service onto the FileProvider/ExecProvider contract.
dependencies {
    compileOnly(project(":addon-api"))
    implementation(project(":addons:container-api"))
    compileOnly(project(":addons:daemon-api"))
    compileOnly(project(":addons:pulse-api"))
    compileOnly(project(":addons:wayland-api"))
    compileOnly(project(":addons:agent-api"))
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
