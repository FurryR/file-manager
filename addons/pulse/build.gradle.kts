plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.pulse"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.pulse"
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

// The embedded PulseAudio host library ships as this plugin's payload; the
// private-process service extracts and loads it.
val nativeOwnerDir = rootProject.layout.projectDirectory.dir("native/build/owners/pulse")
val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }

val stagePulseNative = tasks.register<Sync>("stagePulseNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(nativeOwnerDir) {
        addonAbis.forEach { include("$it/libpulsehost.so") }
    }
    into(layout.buildDirectory.dir("generated/pulseAssets/lib"))
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/pulseAssets"))
}
tasks.named("preBuild").configure { dependsOn(stagePulseNative) }

dependencies {
    compileOnly(project(":addon-api"))
    implementation(project(":addons:pulse-api"))
    compileOnly(project(":uds"))
}
