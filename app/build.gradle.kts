import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.PathSensitivity
import java.io.File
import java.io.IOException

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** Gradle flags are conventionally passed as -Pname (empty value) or -Pname=true. */
fun flag(name: String): Boolean {
    val value = providers.gradleProperty(name).orNull ?: return false
    return value.isEmpty() || value.toBoolean()
}

// Collect every external module on the host and addon release runtime
// classpaths. The licenses/URLs are resolved by scripts/generate-licenses.py
// from POMs, with explicit overrides for JitPack artifacts that ship no POM.
val licenseInventory = layout.buildDirectory.file("reports/licenses/licenses.json")
val generateLicenseReport = tasks.register("generateLicenseReport") {
    group = "reporting"
    description = "Collects external dependencies from every shipped release runtime classpath."
    outputs.file(licenseInventory)
    outputs.upToDateWhen { false }
    doLast {
        val modules = linkedSetOf<Triple<String, String, String>>()
        rootProject.subprojects
            .filter {
                (it.path == ":app" || it.path.startsWith(":addons:")) &&
                    it.plugins.hasPlugin("com.android.application")
            }
            .forEach { module ->
                val configuration =
                    module.configurations.findByName("releaseRuntimeClasspath") ?: return@forEach
                configuration.incoming.resolutionResult.allComponents.forEach { component ->
                    val id = component.id
                    if (id is org.gradle.api.artifacts.component.ModuleComponentIdentifier) {
                        modules += Triple(id.group, id.module, id.version)
                    }
                }
            }
        val dependencies = modules
            .sortedWith(compareBy({ it.first }, { it.second }, { it.third }))
            .map { (group, name, version) ->
                mapOf(
                    "moduleName" to "$group:$name",
                    "moduleVersion" to version,
                )
            }
        val output = licenseInventory.get().asFile
        output.parentFile.mkdirs()
        output.writeText(
            groovy.json.JsonOutput.prettyPrint(
                groovy.json.JsonOutput.toJson(mapOf("dependencies" to dependencies)),
            ),
        )
    }
}

val generateLicenses = tasks.register<Exec>("generateLicenses") {
    group = "reporting"
    description = "Regenerates app/src/main/assets/licenses.json from Gradle (host and addons), Cargo and native license metadata."
    dependsOn(generateLicenseReport)
    workingDir = rootProject.projectDir
    commandLine("python3", "scripts/generate-licenses.py")
}

// ── ABI packaging ────────────────────────────────────────────────────
// Debug is a fast single-ABI build by default; release is universal and is
// what F-Droid and GitHub releases use. A specific ABI can always be forced
// with -Pabi=..., and -Pabi=universal (or all) makes debug universal too.
//
//   ./gradlew assembleDebug                         arm64-v8a only
//   ./gradlew assembleDebug -Pabi=x86_64           one ABI (emulator)
//   ./gradlew assembleDebug -Pabi=universal        all ABIs
//   ./gradlew assembleRelease                      all ABIs + universal
//
// `android.injected.build.abi` is the property an IDE sets when it targets a
// connected device, so a deploy build is filtered the same way.
val allAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
val requestedAbis = providers.gradleProperty("abi").orNull
    ?: providers.gradleProperty("android.injected.build.abi").orNull
val requestedUniversal = requestedAbis
    ?.split(',')
    ?.any { it.trim().equals("universal", ignoreCase = true) || it.trim().equals("all", ignoreCase = true) }
    ?: false
val abiSelection: List<String> = requestedAbis
    ?.split(',')
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() }
    ?.filterNot { it.equals("universal", ignoreCase = true) || it.equals("all", ignoreCase = true) }
    .orEmpty()
val debugAbis: List<String> = when {
    requestedAbis == null -> listOf("arm64-v8a")
    requestedUniversal -> allAbis
    else -> abiSelection
}
val releaseAbis: List<String> = if (abiSelection.isNotEmpty()) abiSelection else allAbis

android {
    namespace = "io.furryr.file"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.furryr.file"
        minSdk = 26
        targetSdk = 28
        // F-Droid reads these values with a regex and checks them against
        // the built APK. Keep them literal and bump both for every release;
        // a generated suffix (git hash, timestamp) breaks `fdroid
        // checkupdates` and the APK version check.
        versionCode = 10001
        versionName = "1.0.1"

        // A single-ABI build must not inherit AAR-provided libs for the other
        // ABIs (libandroidx.graphics.path.so ships all four). No filter means
        // universal: every ABI any source provides stays in the APK.
        if (abiSelection.isNotEmpty()) {
            ndk {
                abiFilters += abiSelection
            }
        }
    }

    // Builtin addon packages are read through `AssetManager.open` into a sink,
    // never `openFd`, so AGP may deflate them like any other asset.

    // The packed addon payload is already LZMA2, so deflating it only wastes
    // build time. The postprocessor stores it for the same reason.
    androidResources {
        noCompress += "lzma2"
    }

    // HiddenApiBypass (LSPosed) is used to reach android.system.Os.recvmsg so we
    // can read SCM_RIGHTS frames ourselves. Play would reject that.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        debug {
            // Keep the default debug loop to one ABI. Without this the
            // universal release filter would package AAR libs for ABIs whose
            // native daemon was not built.
            if (requestedAbis == null) {
                ndk {
                    abiFilters.addAll(debugAbis)
                }
            }
        }
        release {
            // Utilities ship as lib<name>.so, so extraction into
            // nativeLibraryDir no longer needs a debuggable APK.
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Addons declare keeps for host-provided compileOnly dependencies
            // separately from their own APK's proguard-rules.pro. Only the
            // host-specific rules belong in this R8 invocation.
            rootProject.fileTree("addons") { include("*/host-proguard-rules.pro") }
                .files.sortedBy { it.path }
                .forEach { proguardFile(it) }
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes.add("**/libtermux.so")
        // Plugin payloads belong to their plugin APKs; a stale checkout must
        // never smuggle another owner's binary into the host APK.
        listOf(
            "libfiledaemon", "librun0", "libhere", "libagent",
            "libpulsehost", "libwayland_compositor", "libeglshim", "libproot",
            "libadblock",
        ).forEach { jniLibs.excludes.add("**/$it.so") }
        // .proto sources are compile-time inputs only: the lite generated
        // classes never read them. They reach Java resources through the
        // protobuf plugin and the protobuf-javalite artifact's well-known
        // types, so keep them out of the APK.
        // The protobuf-javalite artifact also bundles the serialized
        // descriptor set for google/protobuf/java_features.proto (Editions
        // feature defaults). Nothing in the lite runtime loads it.
        resources.excludes.add("**/*.proto")
        resources.excludes.add("**/*.proto.bin")
        // jspecify's multi-release OSGi manifests are duplicate entries the
        // merge refuses; nothing reads them at runtime. Keep dependency
        // license texts in the APK for attribution.
        resources.excludes.add("META-INF/versions/**/OSGI-INF/MANIFEST.MF")
        resources.excludes.add("DebugProbesKt.bin")
    }


    lint {
        // targetSdk 28 is intentional: the app needs unrestricted storage and
        // root/container features. Play's target-level policy only applies to
        // store distribution; keep it from failing release lint.
        disable += "ExpiredTargetSdkVersion"
    }

    // Native utilities are packaged as lib/<abi>/lib<name>.so so Android
    // extracts them into nativeLibraryDir for both debuggable and release APKs.
}

// ── Native build hook ────────────────────────────────────────────────
// Gradle only packages what is already staged under src/main/jniLibs, so a
// Rust change (or the chroot SELinux backend) silently stayed out of the APK.
// Debug builds only the default device ABI (or -Pabi=...); release builds
// every ABI for a universal APK. -PskipNativeBuild skips both for IDE-only
// builds that reuse staged binaries.
val skipNativeBuild = flag("skipNativeBuild")

val nativeDir = rootProject.layout.projectDirectory.dir("native")
val scriptsDir = rootProject.layout.projectDirectory.dir("scripts")
val jniRoot = layout.projectDirectory.dir("src/main/jniLibs")
val assetsDir = layout.projectDirectory.dir("src/main/assets")

fun registerNativeBuild(name: String, abis: List<String>, descriptionText: String) =
    tasks.register<Exec>(name) {
        group = "build"
        description = descriptionText
        workingDir = rootProject.projectDir
        commandLine(
            "bash",
            scriptsDir.file("build-native.sh").asFile.absolutePath,
            *abis.toTypedArray(),
        )

        inputs.property("abis", abis.joinToString(","))
        inputs.property("nativeOwners", providers.environmentVariable("NATIVE_OWNERS").orElse("all"))
        inputs.files(
            scriptsDir.file("build-native.sh"),
            scriptsDir.file("fetch-xkbdata.sh"),
            rootProject.layout.projectDirectory.file("rust-toolchain.toml"),
            rootProject.layout.projectDirectory.file(".cargo/config.toml"),
            nativeDir.file("Cargo.toml"),
            nativeDir.file("Cargo.lock"),
            nativeDir.file("build.rs"),
            nativeDir.file("egl_shim.c"),
            nativeDir.file("wayland/Cargo.toml"),
            nativeDir.file("wayland/build.rs"),
            nativeDir.file("wayland/native/egl_shim.c"),
            nativeDir.file("run0/Cargo.toml"),
            nativeDir.file("here/Cargo.toml"),
            nativeDir.file("agent/Cargo.toml"),
            nativeDir.file("hub-client/Cargo.toml"),
            nativeDir.file("adblock/Cargo.toml"),
            nativeDir.file("build-libsepol.sh"),
            nativeDir.file("build-7zip.sh"),
            nativeDir.file("build-xkbcommon.sh"),
            nativeDir.file("build-android.sh"),
            nativeDir.file("build-android-aarch64.sh"),
            nativeDir.file("build-proot.sh"),
            nativeDir.file("patches/proot/LICENSE"),
            nativeDir.file("build-pulse.sh"),
            nativeDir.file("sepolicy/shim.c"),
            rootProject.layout.projectDirectory.file("addons/daemon/api/proto/src/main/proto/file_daemon.proto"),
        ).withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.dir(nativeDir.dir("src"))
        inputs.dir(nativeDir.dir("wayland/src"))
        inputs.dir(nativeDir.dir("run0/src"))
        inputs.dir(nativeDir.dir("here/src"))
        inputs.dir(nativeDir.dir("agent/src"))
        inputs.dir(nativeDir.dir("hub-client/src"))
        inputs.dir(nativeDir.dir("adblock/src"))
        inputs.dir(nativeDir.dir("patches"))
        inputs.dir(nativeDir.dir("pulse"))
        inputs.dir(nativeDir.dir("7zip"))

        outputs.dir(rootProject.layout.projectDirectory.dir("native/build/owners/wayland/xkb"))
        outputs.dir(jniRoot)
        outputs.dir(rootProject.layout.projectDirectory.dir("native/build/owners"))
        outputs.files(
            assetsDir.file("native-licenses/LICENSE-libsepol"),
            assetsDir.file("native-licenses/LICENSE-7zip"),
            assetsDir.file("native-licenses/LICENSE-PulseAudio"),
            assetsDir.file("native-licenses/LGPL-2.1"),
            assetsDir.file("native-licenses/COPYING-libsndfile"),
            assetsDir.file("native-licenses/COPYING-libltdl"),
            assetsDir.file("native-licenses/COPYING-talloc"),
        )
    }

val buildNative = registerNativeBuild(
    "buildNative",
    releaseAbis,
    "Builds every release native artifact (all ABIs) and stages them for packaging.",
)
val buildNativeDebug = registerNativeBuild(
    "buildNativeDebug",
    debugAbis,
    "Builds only the debug ABI selection and stages it for packaging.",
)

if (!skipNativeBuild) {
    tasks.configureEach {
        when (name) {
            "preDebugBuild" -> dependsOn(buildNativeDebug)
            "preReleaseBuild" -> dependsOn(buildNative)
        }
    }
}

// ── Release APK post-processing ──────────────────────────────────────
// AGP deflates every entry at zlib level 1 and aapt2 stores resources.arsc,
// so the packaged release APK is ~2 MB larger than a level-9 rewrite. The
// rewrite invalidates any signature, so recompress + zipalign + apksigner run
// as one step after packaging. The script signs with keystore.properties,
// ANDROID_KEYSTORE* env vars, or the debug keystore (sideload only).
// The input name assumes no AGP signingConfig; adding one changes it to
// app-release.apk and this task must be updated (the script strips and
// rebuilds signatures either way).
val postprocessReleaseApk = tasks.register<Exec>("postprocessReleaseApk") {
    group = "build"
    description = "Recompresses (Zopfli when available), aligns and signs the release APK."
    dependsOn("packageRelease")
    workingDir = rootProject.projectDir
    val unsignedApk = layout.buildDirectory.file("outputs/apk/release/app-release-unsigned.apk")
    val signedApk = layout.buildDirectory.file("outputs/apk/release/app-release-signed.apk")
    val postprocessScript = rootProject.layout.projectDirectory.file("scripts/postprocess-release.py")
    inputs.file(unsignedApk)
    inputs.file(postprocessScript)
    outputs.file(signedApk)
    commandLine(
        "python3",
        postprocessScript.asFile.absolutePath,
        unsignedApk.get().asFile.absolutePath,
        signedApk.get().asFile.absolutePath,
    )
}

// F-Droid signs the APK itself. Its build must stop at the unsigned
// package; recompressing and signing locally would produce an unexpected
// output file (and needs a keystore the build server does not have).
val skipPostprocess = flag("skipPostprocess")

// Debug packaging keeps aapt2's stored resources.arsc and AGP's level-1
// deflate; the same rewrite (compressed arsc, level-9/Zopfli entries) is cheap
// and only re-signs the debug artifact, so a sideloaded debug build carries the
// same payload compression as a release build.
val postprocessDebugApk = tasks.register<Exec>("postprocessDebugApk") {
    group = "build"
    description = "Recompresses and re-signs the debug APK in place."
    dependsOn("packageDebug")
    workingDir = rootProject.projectDir
    val debugApk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk")
    val postprocessScript = rootProject.layout.projectDirectory.file("scripts/postprocess-release.py")
    val skipDebugPostprocess = flag("skipDebugPostprocess")
    onlyIf { !skipDebugPostprocess }
    // The task rewrites its own input, so there is no stable up-to-date state.
    outputs.upToDateWhen { false }
    commandLine(
        "python3",
        postprocessScript.asFile.absolutePath,
        debugApk.get().asFile.absolutePath,
        debugApk.get().asFile.absolutePath,
    )
}

// The assemble task is created by AGP after this script is evaluated.
tasks.configureEach {
    if (name == "assembleRelease" && !skipPostprocess) {
        finalizedBy(postprocessReleaseApk)
    }
    if (name == "assembleDebug" && !skipPostprocess) {
        finalizedBy(postprocessDebugApk)
    }
}

// ── Addon staging ────────────────────────────────────────────────────
// Addons ship as signed APKs packed into `assets/addons/<id>.apk.lzma2`.
// Every `:addons:*` module is an addon: list it here and it ships with the
// host, so the asset names never drift from the modules that exist.
val builtinAddons = listOf("agent", "apk", "archive", "browser", "container", "daemon", "editor", "folder", "ftp-server", "hub", "image", "local", "pulse", "remote", "saf", "terminal", "utility", "wayland")
val addonAssetsDir = layout.buildDirectory.dir("generated/addon-assets")
val addonStagingDir = layout.buildDirectory.dir("generated/addon-apks")
val addonPayloadDir = layout.buildDirectory.dir("generated/addon-assets/addons")
val stageAddonApks = tasks.register<Sync>("stageAddonApks") {
    group = "build"
    description = "Stages signed addon APKs before LZMA2 packing."
    builtinAddons.forEach { dependsOn(":addons:$it:packageAddon") }
    into(addonStagingDir)
    builtinAddons.forEach { name ->
        from(rootProject.layout.projectDirectory.dir("addons/$name/build/outputs/addon")) {
            include("addon.apk")
            rename {
                val android = project(":addons:$name").extensions
                    .getByType<com.android.build.api.dsl.ApplicationExtension>()
                "${requireNotNull(android.defaultConfig.applicationId)}.apk"
            }
        }
    }
}
val stageAddons = tasks.register("stageAddons") {
    group = "build"
    description = "Packs staged addon APKs into raw LZMA2 assets."
    dependsOn(stageAddonApks)
    inputs.dir(addonStagingDir)
    // One-time invalidation: older builds left `index.json` here; the runtime
    // now derives ids from the asset names, so the stale file must be dropped.
    inputs.property("indexJson", false)
    inputs.property("assetSuffix", "apk.lzma2")
    outputs.dir(addonPayloadDir)
    doLast {
        val input = addonStagingDir.get().asFile
        val output = addonPayloadDir.get().asFile
        output.deleteRecursively()
        require(output.mkdirs() || output.isDirectory) { "Cannot create ${output.path}" }
        val apks = input.listFiles { file -> file.isFile && file.name.endsWith(".apk") }
            .orEmpty()
            .sortedBy { it.name }
        apks.forEach { apk ->
            val target = File(output, "${apk.name}.lzma2")
            val process = try {
                ProcessBuilder(
                    "xz", "--format=raw", "--lzma2=preset=9e,dict=8MiB", "-c", apk.absolutePath,
                ).redirectOutput(target).start()
            } catch (failure: IOException) {
                error("xz is required to stage addons: ${failure.message}")
            }
            val code = process.waitFor()
            require(code == 0) { "xz failed for ${apk.name} (exit $code)" }
        }
    }
}

android {
    sourceSets["main"].assets.srcDir(addonAssetsDir)
}

tasks.named("preBuild").configure { dependsOn(stageAddons) }


dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation(project(":addon-api"))
    implementation(project(":apk-format"))
    implementation(project(":addon-runtime"))
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
