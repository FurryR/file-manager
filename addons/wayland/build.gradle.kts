plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.wayland"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.wayland"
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

// Compositor + EGL shim natives and the xkb keymap data ship with the plugin.
val nativeOwnerDir = rootProject.layout.projectDirectory.dir("native/build/owners/wayland")
val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }

val stageWaylandNative = tasks.register<Sync>("stageWaylandNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(nativeOwnerDir) {
        addonAbis.forEach {
            include("$it/libwayland_compositor.so")
            include("$it/libeglshim.so")
        }
    }
    into(layout.buildDirectory.dir("generated/waylandAssets/lib"))
}

val stageWaylandXkb = tasks.register<Sync>("stageWaylandXkb") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(rootProject.layout.projectDirectory.dir("native/build/owners/wayland/xkb")) {
        into("xkb")
    }
    // Sync cleans its destination; keep the sibling native tree staged by
    // stageWaylandNative instead of letting the xkb refresh delete it.
    preserve {
        include("lib")
        include("lib/**")
    }
    into(layout.buildDirectory.dir("generated/waylandAssets"))
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/waylandAssets"))
}
tasks.named("preBuild").configure {
    dependsOn(stageWaylandNative, stageWaylandXkb)
}

dependencies {
    compileOnly(project(":addon-api"))
    implementation(project(":addons:wayland-api"))
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.core:core-ktx:1.13.1")
}
