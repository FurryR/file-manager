plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.utility"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.utility"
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
    lint { disable += "ExpiredTargetSdkVersion" }
}

// Ship the run0/here/agent executables as this plugin's payload, with their
// original names so the daemon can link them straight into PATH.
val nativeOwnerDir = rootProject.layout.projectDirectory.dir("native/build/owners/utility")
val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }

val stageUtilityNative = tasks.register<Sync>("stageUtilityNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(nativeOwnerDir) {
        addonAbis.forEach {
            include("$it/librun0.so")
            include("$it/libhere.so")
            include("$it/libagent.so")
            include("$it/libtermux-clipboard-get.so")
            include("$it/libtermux-clipboard-set.so")
            include("$it/libtermux-open.so")
            include("$it/libtermux-open-url.so")
        }
    }
    into(layout.buildDirectory.dir("generated/utilityAssets/lib"))
    rename { it.removePrefix("lib").removeSuffix(".so") }
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/utilityAssets"))
}
tasks.named("preBuild").configure { dependsOn(stageUtilityNative) }

dependencies {
    compileOnly(project(":addon-api"))
    implementation(project(":addons:utility-api"))
    compileOnly(project(":addons:folder-api"))
    compileOnly(project(":addons:browser-api"))
}
