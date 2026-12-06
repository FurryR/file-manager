plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.browser"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.browser"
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
    androidResources {
        // The frontend already carries Brotli-compressed text assets.
        noCompress += "br"
    }
    lint { disable += "ExpiredTargetSdkVersion" }
}

// The browser owns the pinned frontend and serves it through its loopback
// bridge. -PskipDevToolsBuild reuses this browser's staged tree for IDE builds.
val skipDevToolsBuild = project.hasProperty("skipDevToolsBuild")
val devToolsDir = rootProject.layout.projectDirectory.dir("tools/devtools")
val appResDir = rootProject.layout.projectDirectory.dir("app/src/main/res")
val devToolsAssets = layout.buildDirectory.dir("generated/devtoolsAssets")

val installDevTools = tasks.register<Exec>("installDevTools") {
    group = "build"
    description = "Installs the pinned Chrome DevTools frontend npm package."
    workingDir = devToolsDir.asFile
    commandLine("npm", "ci", "--ignore-scripts", "--no-audit", "--no-fund")
    inputs.file(devToolsDir.file("package.json"))
    inputs.file(devToolsDir.file("package-lock.json"))
    outputs.dir(devToolsDir.dir("node_modules"))
}

val syncDevTools = tasks.register<Exec>("syncDevTools") {
    group = "build"
    description = "Stages the pinned Chrome DevTools frontend into the browser's assets."
    dependsOn(installDevTools)
    workingDir = devToolsDir.asFile
    commandLine("npm", "run", "sync")
    environment("DEVTOOLS_OUT", devToolsAssets.get().asFile.resolve("devtools").absolutePath)
    inputs.files(
        devToolsDir.file("package.json"),
        devToolsDir.file("package-lock.json"),
        devToolsDir.file("scripts/sync.mjs"),
    )
    inputs.property(
        "appLocaleDirs",
        providers.provider {
            appResDir.asFile.listFiles().orEmpty()
                .map { it.name }
                .filter { it.startsWith("values-") }
                .sorted()
                .joinToString(",")
        },
    )
    outputs.dir(devToolsAssets)
}

// The ad-block engine is browser-owned: its JNI payload ships with this plugin
// and `AdBlockNative` loads it through the addon class loader's native dir.
val nativeOwnerDir = rootProject.layout.projectDirectory.dir("native/build/owners/browser")
val addonAbis = (extra["addonAbis"] as List<*>).map { it.toString() }

val stageBrowserNative = tasks.register<Sync>("stageBrowserNative") {
    dependsOn(rootProject.extra["addonNativeBuildTask"] as String)
    from(nativeOwnerDir) {
        addonAbis.forEach { include("$it/libadblock.so") }
    }
    into(layout.buildDirectory.dir("generated/browserAssets/lib"))
}

android {
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/browserAssets"))
    sourceSets["main"].assets.srcDir(devToolsAssets)
}
tasks.named("preBuild").configure {
    dependsOn(stageBrowserNative)
    if (!skipDevToolsBuild) dependsOn(syncDevTools)
}

dependencies {
    compileOnly(project(":addon-api"))
    compileOnly(project(":core"))
    compileOnly(platform("androidx.compose:compose-bom:2024.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
    compileOnly("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.webkit:webkit:1.12.1")
    // webkit pins core 1.1.0 on the runtime classpath; consistent resolution
    // would downgrade the compile classpath below the activity supertypes.
    implementation("androidx.core:core-ktx:1.13.1")
}
