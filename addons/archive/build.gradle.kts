plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.archive"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.archive"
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
    lint { disable += "ExpiredTargetSdkVersion" }
}

val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }
val archiveAssets = layout.buildDirectory.dir("generated/archiveAssets")
val stageArchiveNative = tasks.register<Sync>("stageArchiveNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(rootProject.layout.projectDirectory.dir("native/build/owners/archive")) {
        addonAbis.forEach { include("$it/libsevenzip.so") }
    }
    into(archiveAssets.map { it.dir("lib") })
}
android.sourceSets["main"].assets.srcDir(archiveAssets)
tasks.named("preBuild").configure { dependsOn(stageArchiveNative) }

dependencies {
    compileOnly(project(":addon-api"))
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
}
