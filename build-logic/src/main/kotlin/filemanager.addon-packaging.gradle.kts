// Addon payload contract: every addon module ships one signed APK at
// build/outputs/addon/addon.apk. Verify integrity without pinning its signer
// to the host certificate; third-party addons can use their own keys.
//
// Every addon carries only the selected ABI, matching the host APK. A default
// build is arm64-v8a, `-Pabi=<abi>` picks another, and
// `-Pabi=universal` (or `all`) keeps every ABI.
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.artifact.SingleArtifact
import java.io.File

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
val addonAbis: List<String> = when {
    requestedAbis == null -> listOf("arm64-v8a")
    requestedUniversal -> allAbis
    else -> abiSelection
}

// The host stages addons for the selected ABIs only.
extra["addonAbis"] = addonAbis

// Match the host postprocessor's precedence: properties, environment, then
// AGP's debug keystore. A partial custom configuration must never fall back.
val signingPropertiesFile = rootProject.file("keystore.properties")
val signingEnvironment = mapOf(
    "storeFile" to "ANDROID_KEYSTORE",
    "storePassword" to "ANDROID_KEYSTORE_PASSWORD",
    "keyAlias" to "ANDROID_KEY_ALIAS",
    "keyPassword" to "ANDROID_KEY_PASSWORD",
)
val signingSource = if (signingPropertiesFile.exists()) "keystore.properties" else "Android signing environment"
val signingValues: Map<String, String>? = if (signingPropertiesFile.exists()) {
    require(signingPropertiesFile.isFile) { "keystore.properties must be a regular file" }
    providers.fileContents(rootProject.layout.projectDirectory.file("keystore.properties"))
        .asText.get().lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
} else {
    val values = signingEnvironment.mapValues { (_, name) -> providers.environmentVariable(name).orNull }
    if (values.values.any { it != null }) {
        values.mapValues { (_, value) -> value.orEmpty() }
    } else {
        null
    }
}
if (signingValues != null) {
    val missing = signingEnvironment.keys.filter { signingValues[it].isNullOrEmpty() }
    require(missing.isEmpty()) {
        "$signingSource is missing: ${missing.joinToString { if (signingSource == "keystore.properties") it else signingEnvironment.getValue(it) }}"
    }
}

extensions.configure<ApplicationExtension> {
    val addonSigning = if (signingValues == null) {
        signingConfigs.getByName("debug")
    } else {
        signingConfigs.create("addonRelease") {
            val configuredPath = signingValues.getValue("storeFile")
            val expandedPath = when {
                configuredPath == "~" -> System.getProperty("user.home")
                configuredPath.startsWith("~/") -> System.getProperty("user.home") + configuredPath.removePrefix("~")
                else -> configuredPath
            }
            val keystore = rootProject.file(expandedPath)
            require(keystore.isFile) { "$signingSource: keystore file does not exist" }
            storeFile = keystore
            storePassword = signingValues.getValue("storePassword")
            keyAlias = signingValues.getValue("keyAlias")
            keyPassword = signingValues.getValue("keyPassword")
        }
    }
    addonSigning.enableV2Signing = true
    addonSigning.enableV3Signing = true
    buildTypes.named("release") {
        signingConfig = addonSigning
    }
    if (!requestedUniversal) {
        defaultConfig {
            ndk {
                abiFilters += addonAbis
            }
        }
    }
    // The host owns resource package 0x7f. Give every addon a different package
    // id so its numeric resource ids can never alias a host string, style,
    // drawable or icon when the activity context merges both tables.
    androidResources {
        additionalParameters.addAll(
            listOf(
                "--package-id", "0x80",
                "--allow-reserved-package-id",
            ),
        )
    }
    // :proto hands its sources to the build as Java resources and the SSH/FTP
    // runtime pulls a multi-release OSGi manifest from jsch and jspecify; an
    // addon APK reads neither, and the duplicate manifest breaks the merge.
    packaging {
        resources.excludes.add("**/*.proto")
        resources.excludes.add("**/*.proto.bin")
        resources.excludes.add("META-INF/versions/**/OSGI-INF/MANIFEST.MF")
        resources.excludes.add("META-INF/**/LICENSE.txt")
        resources.excludes.add("META-INF/LICENSE.*")
        resources.excludes.add("META-INF/androidx/**/*.version")
        resources.excludes.add("DebugProbesKt.bin")
        resources.excludes.add("kotlin-tooling-metadata.json")
    }
}

// Addons ship minified: their own code shrinks while entry points and the
// reflective stacks stay. Host classes are compileOnly, so the shared rules
// also suppress their absence from the addon classpath.
extensions.configure<com.android.build.gradle.AppExtension> {
    val addonRules = layout.projectDirectory.file("proguard-rules.pro").asFile
    buildTypes.named("release") {
        isMinifyEnabled = true
        proguardFiles(
            getDefaultProguardFile("proguard-android-optimize.txt"),
            rootProject.file("build-logic/addon-minify.pro"),
        )
        // These rules apply only to this addon APK. Host-provided dependencies
        // are kept separately by the app's host-proguard-rules.pro merge.
        if (addonRules.isFile) proguardFile(addonRules)
    }
}

// The host already ships the Kotlin runtime. Excluding it from the addon's
// runtime classpath keeps every APK from carrying a second stdlib copy; the
// Kotlin plugin still puts it on the compile classpath.
configurations.configureEach {
    if (name.endsWith("RuntimeClasspath")) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-common")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
        // The host owns coroutines too; keeping a transitive 1.6.x on the
        // addon runtime would also downgrade the 1.9 compile classpath.
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-android")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-bom")
    }
}

dependencies {
    // Base AndroidX types a Compose addon activity inherits through the host.
    add("compileOnly", "androidx.core:core-ktx:1.13.1")
    add("compileOnly", "androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
}

// A release app builds every ABI through :app:buildNative; a debug build only
// the injected/default ABI through :app:buildNativeDebug. Plugins must depend
// on the variant their host invocation actually runs, otherwise Gradle rejects
// the implicit use of :app:buildNative's owner directories.
extra["addonNativeBuildTask"] =
    if (gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }) {
        ":app:buildNative"
    } else {
        ":app:buildNativeDebug"
    }
rootProject.extensions.extraProperties["addonNativeBuildTask"] = extra["addonNativeBuildTask"]

extensions.configure<ApplicationAndroidComponentsExtension> {
    onVariants(selector().withBuildType("release")) { variant ->
        val apkDirectory = variant.artifacts.get(SingleArtifact.APK)
        val artifactsLoader = variant.artifacts.getBuiltArtifactsLoader()
        // The host packs these APKs into raw LZMA2, so every entry must stay
        // uncompressed before signing; deflating first would make the outer
        // stream compress high-entropy bytes.
        val outputApk = layout.buildDirectory.file("outputs/addon/addon.apk")
        val postprocessScript = rootProject.layout.projectDirectory.file("scripts/postprocess-release.py")
        tasks.register<Exec>("packageAddon") {
            group = "build"
            description = "Stores, aligns and signs the addon APK before outer LZMA2 packing."
            environment("APK_STORE_ALL", "1")
            dependsOn("assembleRelease")
            val apkFile = apkDirectory.map { directory ->
                val artifacts = artifactsLoader.load(directory)
                    ?: throw GradleException("Missing release APK metadata for $path")
                val artifact = artifacts.elements.singleOrNull()
                    ?: throw GradleException("Expected exactly one release addon APK for $path")
                File(artifact.outputFile)
            }
            inputs.file(apkFile)
            inputs.file(postprocessScript)
            inputs.property("storeAll", true)
            outputs.file(outputApk)
            doFirst {
                val source = apkFile.get()
                requireVerifiedAddonApk(source)
                commandLine(
                    "python3",
                    postprocessScript.asFile.absolutePath,
                    source.absolutePath,
                    outputApk.get().asFile.absolutePath,
                )
            }
        }
    }
}
