plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("filemanager.addon-packaging")
}

android {
    namespace = "io.furryr.addon.editor"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.furryr.addon.editor"
        minSdk = 26
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0"
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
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
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    compileOnly(project(":addon-api"))
    compileOnly(project(":addons:daemon-api"))
    compileOnly(project(":core"))
    compileOnly(platform("androidx.compose:compose-bom:2025.10.00"))
    compileOnly("androidx.activity:activity-compose:1.9.3")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("androidx.compose.ui:ui")
    compileOnly("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.github.Rosemoe.sora-editor:editor:0.23.5")
    implementation("io.github.Rosemoe.sora-editor:language-textmate:0.23.5") {
        // Annotation-only at runtime. Its EPL-2.0 POM has no GPL secondary
        // license, and shipping it would make the release classpath
        // GPL-incompatible even though nothing needs it after compilation.
        exclude(group = "org.eclipse.jdt", module = "org.eclipse.jdt.annotation")
    }
}
