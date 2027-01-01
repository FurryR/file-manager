plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.agent"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.agent"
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

// The terminal `agent` client ships as this addon's payload; the daemon links
// it into the shell PATH directory alongside the shell utilities.
val nativeOwnerDir = rootProject.layout.projectDirectory.dir("native/build/owners/agent")
val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }

val stageAgentNative = tasks.register<Sync>("stageAgentNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(nativeOwnerDir) {
        addonAbis.forEach { include("$it/libagent.so") }
    }
    into(layout.buildDirectory.dir("generated/agentAssets/lib"))
    rename { it.removePrefix("lib").removeSuffix(".so") }
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/agentAssets"))
}
tasks.named("preBuild").configure { dependsOn(stageAgentNative) }

dependencies {
    compileOnly(project(":addon-api"))
    compileOnly(project(":addons:daemon-api"))
    implementation(project(":addons:agent-api"))
    compileOnly(project(":core"))
    compileOnly(project(":proto"))
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
}
