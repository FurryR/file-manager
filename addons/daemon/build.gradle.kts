plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.daemon"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.daemon"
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

dependencies {
    compileOnly(project(":addon-api"))
    implementation(project(":addons:daemon-api"))
    compileOnly(project(":addons:utility-api"))
    compileOnly(project(":proto"))
    compileOnly(project(":uds"))
    compileOnly(project(":core"))
    compileOnly("com.google.protobuf:protobuf-javalite:4.28.2")
    compileOnly("dev.rikka.shizuku:api:13.1.5")
    compileOnly("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("net.i2p.crypto:eddsa:0.3.0")
}

// Ship the daemon executable inside the plugin payload. The staging directory is
// generated, never checked in; the host no longer needs it in jniLibs.
val nativeOwnerDir = rootProject.layout.projectDirectory.dir("native/build/owners/daemon")
val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }

val stageDaemonNative = tasks.register<Sync>("stageDaemonNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(nativeOwnerDir) {
        addonAbis.forEach { include("$it/libfiledaemon.so") }
    }
    into(layout.buildDirectory.dir("generated/daemonAssets/lib"))
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/daemonAssets"))
}
tasks.named("preBuild").configure { dependsOn(stageDaemonNative) }
